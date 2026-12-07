package io.github.bytejuno.thetacore.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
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
    SettingsPage(strings.get(R.string.backup_title), back, canGoBack = !busy) {
        SettingsHintText(strings.get(R.string.backup_security))
        SettingsHintText(strings.get(R.string.backup_scope))
        SettingsItemGroup(BackupSection.entries.size) { index ->
            val section = BackupSection.entries[index]
            SettingsSwitchRow(strings.get(section.label()), section in selected, { checked ->
                onSelect(if (checked) selected + section else selected - section)
            }, enabled = !busy)
        }
        Button(onClick = onExport, enabled = !busy && selected.isNotEmpty()) { Text(strings.get(R.string.backup_export)) }
        OutlinedButton(onClick = onOpen, enabled = !busy && selected.isNotEmpty()) { Text(strings.get(R.string.backup_open)) }
        if (busy) { CircularProgressIndicator(); Text(strings.get(R.string.backup_working)) }
        result?.let { Text(strings.get(it)) }
    }
    if (preview != null) {
        val restoring = selected intersect preview.sections
        AlertDialog(onDismissRequest = { if (!busy) onDismiss() },
            title = { Text(strings.get(R.string.backup_confirm_title)) },
            text = { Column {
                Text(strings.get(R.string.backup_preview, DateFormat.getDateTimeInstance().format(Date(preview.createdAtEpochMs)),
                    preview.fileCount, preview.totalBytes))
                preview.sections.sortedBy { it.ordinal }.forEach { Text(strings.get(it.label())) }
                Text(strings.get(R.string.backup_replace_warning))
                restoring.sortedBy { it.ordinal }.forEach { Text(strings.get(R.string.backup_selected_section, strings.get(it.label()))) }
            } },
            confirmButton = { TextButton(onClick = { onRestore(restoring) }, enabled = !busy && restoring.isNotEmpty()) {
                Text(strings.get(R.string.backup_confirm))
            } },
            dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(strings.get(R.string.backup_cancel)) } })
    }
}

internal fun BackupSection.label(): Int = when (this) {
    BackupSection.CONFIG -> R.string.backup_config
    BackupSection.SESSIONS_AND_MEMORY -> R.string.backup_sessions
    BackupSection.WORKSPACE -> R.string.backup_workspace
    BackupSection.SCRIPTS -> R.string.backup_scripts
}
