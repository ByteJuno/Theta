package io.github.bytejuno.thetacore.backup

import android.net.Uri
import android.provider.DocumentsContract
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal const val AUTO_BACKUP_PREFIX = "theta-auto-backup-"
internal const val AUTO_BACKUP_SUFFIX = ".zip"
internal const val AUTO_BACKUP_ERR_PERMISSION_REVOKED = "permission_revoked"
internal const val AUTO_BACKUP_ERR_UNREADABLE = "unreadable_source"
internal const val DEFAULT_AUTO_BACKUP_RETENTION = 5
internal const val MIN_AUTO_BACKUP_RETENTION = 1
internal const val MAX_AUTO_BACKUP_RETENTION = 30
internal val AUTO_BACKUP_RETENTION_CHOICES = listOf(1, 3, 5, 10, 20)

private val autoBackupStamp = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss").withZone(ZoneOffset.UTC)

internal enum class AutoBackupInterval(val hours: Long) {
    DAILY(24L),
    EVERY_3_DAYS(72L),
    WEEKLY(168L),
}

internal data class AutoBackupSettings(
    val enabled: Boolean = false,
    val treeUri: String? = null,
    val folderLabel: String? = null,
    val interval: AutoBackupInterval = AutoBackupInterval.DAILY,
    val retentionCount: Int = DEFAULT_AUTO_BACKUP_RETENTION,
    val sections: Set<BackupSection> = BackupSection.entries.toSet(),
    val lastRunAtMs: Long? = null,
    val lastSuccess: Boolean? = null,
    val lastFileName: String? = null,
    val lastError: String? = null,
    val lastSkippedCount: Int? = null,
    val lastSkippedPath: String? = null,
    val lastRootCount: Int? = null,
) {
    val isReadyToSchedule: Boolean
        get() = enabled && !treeUri.isNullOrBlank() && sections.isNotEmpty()

    fun normalized(): AutoBackupSettings = copy(
        treeUri = treeUri?.trim()?.takeIf { it.isNotEmpty() && it.length <= 2048 },
        folderLabel = folderLabel?.trim()?.takeIf { it.isNotEmpty() }?.take(256),
        retentionCount = retentionCount.coerceIn(MIN_AUTO_BACKUP_RETENTION, MAX_AUTO_BACKUP_RETENTION),
        sections = sections.ifEmpty { BackupSection.entries.toSet() },
        lastFileName = lastFileName?.trim()?.takeIf { it.isNotEmpty() }?.take(256),
        lastError = lastError?.trim()?.takeIf { it.isNotEmpty() }?.take(240),
        lastSkippedCount = lastSkippedCount?.takeIf { it > 0 },
        lastSkippedPath = lastSkippedPath?.trim()?.takeIf { it.isNotEmpty() }?.take(240),
        lastRootCount = lastRootCount?.takeIf { it > 0 },
    )
}

internal data class AutoBackupFileEntry(
    val documentId: String,
    val displayName: String,
    val lastModifiedMs: Long,
)

internal fun isAutoBackupFileName(name: String): Boolean =
    name.startsWith(AUTO_BACKUP_PREFIX) && name.endsWith(AUTO_BACKUP_SUFFIX)

internal fun formatAutoBackupFileName(epochMs: Long): String =
    "$AUTO_BACKUP_PREFIX${autoBackupStamp.format(Instant.ofEpochMilli(epochMs))}$AUTO_BACKUP_SUFFIX"

/**
 * Selects oldest auto-backup archives beyond [retentionCount] for pruning.
 * Never selects manual backups (`theta-backup-*.zip`) or unrelated user files.
 */
internal fun selectAutoBackupFilesToPrune(
    files: List<AutoBackupFileEntry>,
    retentionCount: Int,
): List<AutoBackupFileEntry> {
    val keep = retentionCount.coerceIn(MIN_AUTO_BACKUP_RETENTION, MAX_AUTO_BACKUP_RETENTION)
    val managed = files
        .filter { isAutoBackupFileName(it.displayName) }
        .sortedWith(
            compareByDescending<AutoBackupFileEntry> { it.lastModifiedMs }
                .thenByDescending { it.displayName },
        )
    return if (managed.size <= keep) emptyList() else managed.drop(keep)
}

internal fun extractAutoBackupFolderLabel(uri: Uri): String {
    val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
    val raw = docId.ifBlank { uri.lastPathSegment.orEmpty() }
    val cleaned = raw.substringAfter(':', raw).trim('/').take(120)
    return cleaned.ifBlank { uri.authority.orEmpty().take(80) }
}

/** Device-local auto-backup configuration; SAF tree URIs are device-bound and excluded from ZIP exports. */
internal class AutoBackupStore(directory: File) {
    private val file = File(directory, "auto-backup.json").canonicalFile
    private val store = synchronized(stores) {
        stores.getOrPut(file.path) {
            DataStoreFactory.create(
                storage = OkioStorage(FileSystem.SYSTEM, AutoBackupOkioSerializer, producePath = { file.toOkioPath() }),
                corruptionHandler = ReplaceFileCorruptionHandler { AutoBackupSettings() },
            )
        }
    }

    val data get() = store.data
    suspend fun read(): AutoBackupSettings = data.first()
    suspend fun update(change: (AutoBackupSettings) -> AutoBackupSettings): AutoBackupSettings =
        store.updateData { change(it).normalized() }

    companion object {
        private val stores = mutableMapOf<String, DataStore<AutoBackupSettings>>()
    }
}

private object AutoBackupOkioSerializer : OkioSerializer<AutoBackupSettings> {
    override val defaultValue = AutoBackupSettings()
    override suspend fun readFrom(source: BufferedSource): AutoBackupSettings =
        AutoBackupCodec.decode(source.readByteArray())

    override suspend fun writeTo(t: AutoBackupSettings, sink: BufferedSink) {
        sink.write(AutoBackupCodec.encode(t))
    }
}

internal object AutoBackupCodec {
    private const val MAX_BYTES = 64 * 1024

    fun encode(settings: AutoBackupSettings): ByteArray {
        val clean = settings.normalized()
        return buildJsonObject {
            put("version", 1)
            put("enabled", clean.enabled)
            clean.treeUri?.let { put("treeUri", it) }
            clean.folderLabel?.let { put("folderLabel", it) }
            put("interval", clean.interval.name)
            put("retentionCount", clean.retentionCount)
            putJsonArray("sections") {
                clean.sections.sortedBy { it.ordinal }.forEach { add(it.name) }
            }
            clean.lastRunAtMs?.let { put("lastRunAtMs", it) }
            clean.lastSuccess?.let { put("lastSuccess", it) }
            clean.lastFileName?.let { put("lastFileName", it) }
            clean.lastError?.let { put("lastError", it) }
            clean.lastSkippedCount?.let { put("lastSkippedCount", it) }
            clean.lastSkippedPath?.let { put("lastSkippedPath", it) }
            clean.lastRootCount?.let { put("lastRootCount", it) }
        }.toString().toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray): AutoBackupSettings {
        if (bytes.isEmpty()) return AutoBackupSettings()
        if (bytes.size > MAX_BYTES) throw CorruptionException("Auto backup config exceeds size limit")
        return try {
            val obj = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            require(obj.getValue("version").jsonPrimitive.int == 1)
            val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: false
            val treeUri = obj["treeUri"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.contentOrNull
            val folderLabel = obj["folderLabel"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.contentOrNull
            val interval = obj["interval"]?.jsonPrimitive?.contentOrNull
                ?.let { runCatching { AutoBackupInterval.valueOf(it) }.getOrNull() }
                ?: AutoBackupInterval.DAILY
            val retention = obj["retentionCount"]?.jsonPrimitive?.intOrNull ?: DEFAULT_AUTO_BACKUP_RETENTION
            val sections = (obj["sections"] as? JsonArray)
                ?.mapNotNull { el ->
                    el.jsonPrimitive.contentOrNull?.let { name ->
                        runCatching { BackupSection.valueOf(name) }.getOrNull()
                    }
                }
                ?.toSet()
                ?.ifEmpty { BackupSection.entries.toSet() }
                ?: BackupSection.entries.toSet()
            val lastRunAtMs = obj["lastRunAtMs"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.longOrNull
            val lastSuccess = obj["lastSuccess"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.booleanOrNull
            val lastFileName = obj["lastFileName"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.contentOrNull
            val lastError = obj["lastError"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.contentOrNull
            val lastSkippedCount = obj["lastSkippedCount"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.intOrNull
            val lastSkippedPath = obj["lastSkippedPath"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.contentOrNull
            val lastRootCount = obj["lastRootCount"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.intOrNull
            AutoBackupSettings(
                enabled = enabled,
                treeUri = treeUri,
                folderLabel = folderLabel,
                interval = interval,
                retentionCount = retention,
                sections = sections,
                lastRunAtMs = lastRunAtMs,
                lastSuccess = lastSuccess,
                lastFileName = lastFileName,
                lastError = lastError,
                lastSkippedCount = lastSkippedCount,
                lastSkippedPath = lastSkippedPath,
                lastRootCount = lastRootCount,
            ).normalized()
        } catch (error: Exception) {
            throw CorruptionException("Invalid auto backup settings", error)
        }
    }
}
