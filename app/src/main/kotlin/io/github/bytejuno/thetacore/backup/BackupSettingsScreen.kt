package io.github.bytejuno.thetacore.backup

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

internal data class AutoBackupUiState(
    val settings: AutoBackupSettings,
    val onToggleEnabled: (Boolean) -> Unit,
    val onPickFolder: () -> Unit,
    val onSelectInterval: (AutoBackupInterval) -> Unit,
    val onSelectRetention: (Int) -> Unit,
    val onRunNow: () -> Unit,
)

private fun backupFailureMessage(error: Throwable): Int = when (error) {
    is BackupLimitException -> backupFailureMessageForCode(error.limit.code)
    else -> R.string.backup_failed
}

private fun backupFailureMessageForCode(code: String?): Int = when (code) {
    BackupLimit.FILE_SIZE.code -> R.string.backup_failed_file_limit
    BackupLimit.TOTAL_SIZE.code -> R.string.backup_failed_total_limit
    BackupLimit.ENTRY_COUNT.code -> R.string.backup_failed_entry_limit
    BackupLimit.MANIFEST_SIZE.code -> R.string.backup_failed_manifest_limit
    else -> R.string.backup_failed
}

private fun autoBackupFailureMessage(code: String?): Int? = when (code) {
    AUTO_BACKUP_ERR_UNREADABLE -> R.string.auto_backup_last_failed_unreadable
    BackupLimit.FILE_SIZE.code -> R.string.auto_backup_last_failed_file_limit
    BackupLimit.TOTAL_SIZE.code -> R.string.auto_backup_last_failed_total_limit
    BackupLimit.ENTRY_COUNT.code -> R.string.auto_backup_last_failed_entry_limit
    BackupLimit.MANIFEST_SIZE.code -> R.string.auto_backup_last_failed_manifest_limit
    else -> null
}

@Composable
internal fun BackupSettingsScreen(back: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val transfer = remember(app) { BackupTransfer(app) }
    val autoStore = remember(app) { AutoBackupStore(app.noBackupFilesDir) }
    val autoSettings by autoStore.data.collectAsState(initial = AutoBackupSettings())
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(BackupSection.entries.toSet()) }
    var sectionsSynced by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Int?>(null) }
    var pending by remember { mutableStateOf<Pair<File, BackupPreview>?>(null) }
    var exportSelection by remember { mutableStateOf(selected) }
    var enableAfterFolderPick by remember { mutableStateOf(false) }

    LaunchedEffect(autoSettings.sections) {
        if (!sectionsSynced && autoSettings.sections.isNotEmpty()) {
            selected = autoSettings.sections
            sectionsSynced = true
        }
    }

    fun operate(action: suspend () -> Unit) {
        busy = true; result = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { result = backupFailureMessage(error) }
            finally { busy = false }
        }
    }

    fun updateAuto(change: (AutoBackupSettings) -> AutoBackupSettings) {
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    autoStore.update(change).also { AutoBackupScheduler.syncSchedule(app, it) }
                }
                if (updated.lastError == AUTO_BACKUP_ERR_PERMISSION_REVOKED) {
                    result = R.string.auto_backup_permission_lost
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { result = backupFailureMessage(error) }
        }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(AndroidBackup.MIME)) { uri ->
        if (uri != null) operate {
            withContext(Dispatchers.IO) { transfer.export(uri, exportSelection) }
            result = R.string.backup_exported
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) operate {
            pending?.first?.delete()
            pending = withContext(Dispatchers.IO) { transfer.inspect(uri) }
        }
    }
    val pickAutoFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        val shouldEnable = enableAfterFolderPick
        enableAfterFolderPick = false
        if (treeUri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { app.contentResolver.takePersistableUriPermission(treeUri, flags) }
            val label = extractAutoBackupFolderLabel(treeUri)
            val chosenSections = selected.ifEmpty { BackupSection.entries.toSet() }
            updateAuto { current ->
                current.copy(
                    treeUri = treeUri.toString(),
                    folderLabel = label,
                    enabled = if (shouldEnable) true else current.enabled,
                    sections = chosenSections,
                    lastError = null,
                )
            }
        }
    }
    DisposableEffect(Unit) { onDispose { pending?.first?.delete() } }

    val autoUi = AutoBackupUiState(
        settings = autoSettings,
        onToggleEnabled = { checked ->
            if (checked && autoSettings.treeUri.isNullOrBlank()) {
                enableAfterFolderPick = true
                pickAutoFolder.launch(null)
            } else {
                val chosenSections = selected.ifEmpty { BackupSection.entries.toSet() }
                updateAuto { it.copy(enabled = checked, sections = chosenSections) }
            }
        },
        onPickFolder = {
            enableAfterFolderPick = false
            pickAutoFolder.launch(null)
        },
        onSelectInterval = { interval ->
            updateAuto { it.copy(interval = interval) }
        },
        onSelectRetention = { retention ->
            updateAuto { it.copy(retentionCount = retention) }
        },
        onRunNow = {
            operate {
                val chosenSections = selected.ifEmpty { BackupSection.entries.toSet() }
                withContext(Dispatchers.IO) {
                    autoStore.update { it.copy(sections = chosenSections) }
                }
                when (val outcome = AutoBackupScheduler.runOnce(app, requireEnabled = false)) {
                    is AutoBackupRunOutcome.Succeeded -> result = R.string.auto_backup_ran_ok
                    is AutoBackupRunOutcome.Failed -> result = if (outcome.reason == AUTO_BACKUP_ERR_PERMISSION_REVOKED) {
                        R.string.auto_backup_permission_lost
                    } else backupFailureMessageForCode(outcome.reason)
                    is AutoBackupRunOutcome.Skipped -> result = R.string.backup_failed
                }
            }
        },
    )

    BackupSettingsContent(
        selected = selected,
        busy = busy || restarting,
        result = result,
        preview = pending?.second,
        onSelect = { next ->
            selected = next
            if (next.isNotEmpty() && autoSettings.enabled) {
                updateAuto { it.copy(sections = next) }
            }
        },
        onExport = { exportSelection = selected; create.launch(AndroidBackup.fileName()) },
        onOpen = { open.launch(AndroidBackup.MIME_TYPES) },
        onDismiss = { pending?.first?.delete(); pending = null },
        onRestore = { sections ->
            val archive = pending?.first
            if (archive != null) operate {
                withContext(Dispatchers.IO) { transfer.restore(archive, sections) }
                restarting = true
            }
        },
        back = back,
        autoBackup = autoUi,
    )
}

@Composable
internal fun BackupSettingsContent(
    selected: Set<BackupSection>, busy: Boolean, result: Int?, preview: BackupPreview?,
    onSelect: (Set<BackupSection>) -> Unit, onExport: () -> Unit, onOpen: () -> Unit,
    onDismiss: () -> Unit, onRestore: (Set<BackupSection>) -> Unit, back: () -> Unit,
    autoBackup: AutoBackupUiState? = null,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val context = LocalContext.current
    SettingsPage(strings.get(R.string.backup_title), back, canGoBack = !busy) {
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.get(R.string.backup_security), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(strings.get(R.string.backup_scope), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SettingsSectionTitle(strings.get(R.string.batch_d_backup_sections))
        SettingsItemGroup(BackupSection.entries.size) { index ->
            val section = BackupSection.entries[index]
            SettingsSwitchRow(strings.get(section.label()), section in selected, { checked ->
                onSelect(if (checked) selected + section else selected - section)
            }, enabled = !busy)
        }
        ThetaPrimaryButton(onClick = onExport, enabled = !busy && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(strings.get(R.string.backup_export))
        }
        if (autoBackup != null) {
            val auto = autoBackup.settings
            SettingsSectionTitle(strings.get(R.string.auto_backup_section))
            SettingsCard {
                SettingsSwitchRow(
                    title = strings.get(R.string.auto_backup_enable),
                    checked = auto.enabled,
                    onCheckedChange = autoBackup.onToggleEnabled,
                    subtitle = strings.get(R.string.auto_backup_enable_subtitle),
                    enabled = !busy && selected.isNotEmpty(),
                )
                SettingsCardDivider()
                SettingsLink(
                    title = strings.get(R.string.auto_backup_folder),
                    summary = auto.folderLabel ?: strings.get(R.string.auto_backup_folder_unset),
                    enabled = !busy,
                    onClick = autoBackup.onPickFolder,
                )
                SettingsCardDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 8.dp)) {
                    Text(strings.get(R.string.auto_backup_interval), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface)
                }
                SettingsChoiceTiles(
                    choices = AutoBackupInterval.entries.map { it to strings.get(it.label()) },
                    selected = auto.interval,
                    enabled = !busy,
                    onSelect = autoBackup.onSelectInterval,
                )
                SettingsCardDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 8.dp)) {
                    Text(strings.get(R.string.auto_backup_retention), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface)
                }
                SettingsChoiceTiles(
                    choices = AUTO_BACKUP_RETENTION_CHOICES.map { count ->
                        count to strings.get(R.string.auto_backup_retention_count, count)
                    },
                    selected = auto.retentionCount,
                    enabled = !busy,
                    onSelect = autoBackup.onSelectRetention,
                )
                Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsHintText(strings.get(R.string.auto_backup_retention_hint))
                    val lastFailure = autoBackupFailureMessage(auto.lastError)
                    val lastStatus = when {
                        auto.lastRunAtMs == null -> strings.get(R.string.auto_backup_never)
                        auto.lastSuccess == true -> strings.get(
                            R.string.auto_backup_last_success,
                            DateFormat.getDateTimeInstance().format(Date(auto.lastRunAtMs)),
                            auto.lastFileName.orEmpty(),
                        )
                        auto.lastError == AUTO_BACKUP_ERR_PERMISSION_REVOKED ->
                            strings.get(R.string.auto_backup_permission_lost)
                        lastFailure != null -> strings.get(
                            lastFailure,
                            DateFormat.getDateTimeInstance().format(Date(auto.lastRunAtMs)),
                        )
                        else -> strings.get(
                            R.string.auto_backup_last_failed,
                            DateFormat.getDateTimeInstance().format(Date(auto.lastRunAtMs)),
                        )
                    }
                    Text(
                        lastStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (auto.lastSuccess == false) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val skippedCount = auto.lastSkippedCount ?: 0
                    if (auto.lastSuccess == true && skippedCount > 0) {
                        Text(
                            strings.get(
                                R.string.auto_backup_skipped_files,
                                skippedCount,
                                auto.lastSkippedPath.orEmpty(),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    val rootCount = auto.lastRootCount ?: 0
                    if (auto.lastSuccess == true && rootCount > 0) {
                        Text(
                            strings.get(R.string.auto_backup_root_files, rootCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            ThetaSecondaryButton(
                onClick = autoBackup.onRunNow,
                enabled = !busy && selected.isNotEmpty() && !auto.treeUri.isNullOrBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(strings.get(R.string.auto_backup_run_now))
            }
        }
        SettingsSectionTitle(strings.get(R.string.batch_d_restore_sections))
        ThetaSecondaryButton(onClick = onOpen, enabled = !busy && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(strings.get(R.string.backup_open))
        }
        if (busy || result != null) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) {
                    ThetaLinearProgress(Modifier.fillMaxWidth())
                    Text(strings.get(R.string.backup_working), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                result?.let {
                    val isError = it == R.string.backup_failed || it == R.string.auto_backup_permission_lost
                    Text(strings.get(it), style = MaterialTheme.typography.bodySmall,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
    if (preview != null) {
        val restoring = selected intersect preview.sections
        ThetaDialog(
            title = strings.get(R.string.backup_confirm_title),
            onDismissRequest = { if (!busy) onDismiss() },
            confirmLabel = strings.get(R.string.backup_confirm),
            onConfirm = { onRestore(restoring) },
            confirmEnabled = !busy && restoring.isNotEmpty(),
            dismissLabel = strings.get(R.string.backup_cancel),
            onDismiss = onDismiss,
            dismissEnabled = !busy,
            destructive = true,
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(strings.get(R.string.batch_d_backup_created, DateFormat.getDateTimeInstance().format(Date(preview.createdAtEpochMs))),
                            style = MaterialTheme.typography.bodyMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SettingsStatusBadge(strings.get(R.string.batch_d_backup_files, preview.fileCount), positive = false)
                            SettingsStatusBadge(android.text.format.Formatter.formatShortFileSize(context, preview.totalBytes), positive = false)
                        }
                    }
                }
                SettingsSectionTitle(strings.get(R.string.batch_d_backup_available))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    preview.sections.sortedBy { it.ordinal }.forEach { SettingsStatusBadge(strings.get(it.label()), positive = it in restoring) }
                }
                Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = thetaShape(Corner.TILE)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(strings.get(R.string.backup_replace_warning), style = MaterialTheme.typography.bodyMedium)
                        restoring.sortedBy { it.ordinal }.forEach {
                            Text(strings.get(R.string.backup_selected_section, strings.get(it.label())), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

internal fun BackupSection.label(): Int = when (this) {
    BackupSection.CONFIG -> R.string.backup_config
    BackupSection.SESSIONS_AND_MEMORY -> R.string.backup_sessions
    BackupSection.WORKSPACE -> R.string.backup_workspace
    BackupSection.SCRIPTS -> R.string.backup_scripts
}

internal fun AutoBackupInterval.label(): Int = when (this) {
    AutoBackupInterval.DAILY -> R.string.auto_backup_interval_daily
    AutoBackupInterval.EVERY_3_DAYS -> R.string.auto_backup_interval_3_days
    AutoBackupInterval.WEEKLY -> R.string.auto_backup_interval_weekly
}
