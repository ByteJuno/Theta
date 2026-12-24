package io.github.bytejuno.thetacore.backup

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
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

@Composable
internal fun BackupSettingsScreen(back: () -> Unit) {
    val context = LocalContext.current
    val transfer = remember(context) { BackupTransfer(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(BackupSection.entries.toSet()) }
    var busy by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Int?>(null) }
    var pending by remember { mutableStateOf<Pair<File, BackupPreview>?>(null) }
    var exportSelection by remember { mutableStateOf(selected) }
    fun operate(action: suspend () -> Unit) {
        busy = true; result = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { result = R.string.backup_failed }
            finally { busy = false }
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
    DisposableEffect(Unit) { onDispose { pending?.first?.delete() } }
    BackupSettingsContent(selected, busy || restarting, result, pending?.second, onSelect = { selected = it },
        onExport = { exportSelection = selected; create.launch(AndroidBackup.fileName()) },
        onOpen = { open.launch(AndroidBackup.MIME_TYPES) },
        onDismiss = { pending?.first?.delete(); pending = null },
        onRestore = { sections ->
            val archive = pending?.first
            if (archive != null) operate {
                withContext(Dispatchers.IO) { transfer.restore(archive, sections) }
                restarting = true
            }
        }, back = back)
}

@Composable
internal fun BackupSettingsContent(
    selected: Set<BackupSection>, busy: Boolean, result: Int?, preview: BackupPreview?,
    onSelect: (Set<BackupSection>) -> Unit, onExport: () -> Unit, onOpen: () -> Unit,
    onDismiss: () -> Unit, onRestore: (Set<BackupSection>) -> Unit, back: () -> Unit,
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
                    Text(strings.get(it), style = MaterialTheme.typography.bodySmall,
                        color = if (it == R.string.backup_failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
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
