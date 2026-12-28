package io.github.bytejuno.thetacore.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.bytejuno.thetacore.ThetaApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

internal const val AUTO_BACKUP_WORK_NAME = "theta-auto-backup"
private const val AUTO_BACKUP_LOG_TAG = "ThetaAutoBackup"

internal sealed interface AutoBackupRunOutcome {
    data class Succeeded(val fileName: String, val prunedCount: Int) : AutoBackupRunOutcome
    data class Skipped(val reason: String) : AutoBackupRunOutcome
    data class Failed(val reason: String) : AutoBackupRunOutcome
}

internal fun autoBackupFailureCode(error: Exception): String = when (error) {
    is BackupLimitException -> error.limit.code
    is java.nio.file.AccessDeniedException -> AUTO_BACKUP_ERR_UNREADABLE
    else -> error.javaClass.simpleName
}

internal object AutoBackupScheduler {
    private val runMutex = Mutex()

    fun syncSchedule(context: Context, settings: AutoBackupSettings) {
        val work = WorkManager.getInstance(context.applicationContext)
        if (!settings.isReadyToSchedule) {
            work.cancelUniqueWork(AUTO_BACKUP_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(
            settings.interval.hours,
            TimeUnit.HOURS,
        )
            .setConstraints(constraints)
            .addTag(AUTO_BACKUP_WORK_NAME)
            .build()
        work.enqueueUniquePeriodicWork(
            AUTO_BACKUP_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    suspend fun syncFromStore(context: Context) {
        val app = context.applicationContext
        val settings = AutoBackupStore(app.noBackupFilesDir).read()
        syncSchedule(app, settings)
    }

    suspend fun runOnce(
        context: Context,
        requireEnabled: Boolean = true,
        now: () -> Long = System::currentTimeMillis,
    ): AutoBackupRunOutcome = withContext(Dispatchers.IO) {
        runMutex.withLock {
            val app = context.applicationContext
            if (isSafeModeBlocked(app)) {
                return@withLock AutoBackupRunOutcome.Skipped("safe_mode")
            }
            val store = AutoBackupStore(app.noBackupFilesDir)
            val settings = store.read()
            if (requireEnabled && !settings.enabled) {
                return@withLock AutoBackupRunOutcome.Skipped("disabled")
            }
            val rawTree = settings.treeUri?.takeIf { it.isNotBlank() }
                ?: return@withLock AutoBackupRunOutcome.Failed("no_folder")
            val sections = settings.sections.ifEmpty { BackupSection.entries.toSet() }
            val treeUri = Uri.parse(rawTree)
            val timestamp = now()
            val resolver = app.contentResolver
            val hasWriteGrant = resolver.persistedUriPermissions.any { perm ->
                perm.uri == treeUri && perm.isWritePermission
            }
            if (!hasWriteGrant) {
                val reason = AUTO_BACKUP_ERR_PERMISSION_REVOKED
                store.update {
                    it.copy(
                        lastRunAtMs = timestamp,
                        lastSuccess = false,
                        lastError = reason,
                        lastSkippedCount = null,
                        lastSkippedPath = null,
                        lastRootCount = null,
                    )
                }
                return@withLock AutoBackupRunOutcome.Failed(reason)
            }
            val fileName = formatAutoBackupFileName(timestamp)
            var createdUri: Uri? = null
            try {
                val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
                createdUri = DocumentsContract.createDocument(resolver, parentUri, AndroidBackup.MIME, fileName)
                    ?: throw IllegalStateException("create_document_null")
                val preview = BackupTransfer(app).export(createdUri, sections)
                if (preview.skipped.isNotEmpty()) {
                    Log.w(
                        AUTO_BACKUP_LOG_TAG,
                        "Auto backup skipped ${preview.skipped.size} unreadable entries: ${preview.skipped.take(5)}",
                    )
                }
                if (preview.elevated.isNotEmpty()) {
                    Log.i(
                        AUTO_BACKUP_LOG_TAG,
                        "Auto backup read ${preview.elevated.size} entries through root: ${preview.elevated.take(5)}",
                    )
                }
                val pruned = pruneOldBackups(app, treeUri, treeDocId, settings.retentionCount)
                store.update {
                    it.copy(
                        lastRunAtMs = timestamp,
                        lastSuccess = true,
                        lastFileName = fileName,
                        lastError = null,
                        lastSkippedCount = preview.skipped.size.takeIf { count -> count > 0 },
                        lastSkippedPath = preview.skipped.firstOrNull(),
                        lastRootCount = preview.elevated.size.takeIf { count -> count > 0 },
                    )
                }
                AutoBackupRunOutcome.Succeeded(fileName, pruned)
            } catch (cancelled: CancellationException) {
                createdUri?.let { uri -> runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
                throw cancelled
            } catch (error: Exception) {
                createdUri?.let { uri -> runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
                val code = autoBackupFailureCode(error)
                Log.w(AUTO_BACKUP_LOG_TAG, "Scheduled auto backup failed: $code", error)
                store.update {
                    it.copy(
                        lastRunAtMs = timestamp,
                        lastSuccess = false,
                        lastError = code,
                        lastSkippedCount = null,
                        lastSkippedPath = null,
                        lastRootCount = null,
                    )
                }
                AutoBackupRunOutcome.Failed(code)
            }
        }
    }

    private fun isSafeModeBlocked(app: Context): Boolean {
        val theta = app as? ThetaApplication ?: return false
        return runCatching { theta.crashRecovery.policy.let { it.skipCode || it.skipData } }.getOrDefault(false)
    }

    private fun pruneOldBackups(context: Context, treeUri: Uri, treeDocId: String, retentionCount: Int): Int {
        val resolver = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val entries = mutableListOf<AutoBackupFileEntry>()
        runCatching {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else null
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    val modified = if (modIdx >= 0) cursor.getLong(modIdx) else 0L
                    if (!docId.isNullOrBlank() && !name.isNullOrBlank()) {
                        entries += AutoBackupFileEntry(docId, name, modified)
                    }
                }
            }
        }
        val toPrune = selectAutoBackupFilesToPrune(entries, retentionCount)
        var removed = 0
        for (item in toPrune) {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, item.documentId)
            if (runCatching { DocumentsContract.deleteDocument(resolver, docUri) }.getOrDefault(false)) {
                removed++
            }
        }
        return removed
    }
}

class AutoBackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        return when (AutoBackupScheduler.runOnce(applicationContext, requireEnabled = true)) {
            is AutoBackupRunOutcome.Succeeded, is AutoBackupRunOutcome.Skipped -> Result.success()
            is AutoBackupRunOutcome.Failed -> Result.success()
        }
    }
}
