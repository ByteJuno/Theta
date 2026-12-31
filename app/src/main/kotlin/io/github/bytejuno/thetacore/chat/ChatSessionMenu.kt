package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.agent.ledger.SESSION_TITLE_LIMIT
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.ledger.normalizedSessionTitle
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.workspace.WorkspaceChangesSheet
import io.github.bytejuno.thetacore.workspace.WorkspaceManager

@Composable
internal fun ChatSessionMenu(entry: SessionPreview, enabled: Boolean, actions: ChatUiActions,
    groups: List<SessionGroup> = emptyList(),
    canExport: Boolean = enabled, canDelete: Boolean = enabled,
    selectMultiple: (() -> Unit)? = null,
    delete: () -> Unit) {
    val strings = uiStrings()
    var expanded by remember { mutableStateOf(false) }
    var renaming by rememberSaveable(entry.sessionId) { mutableStateOf(false) }
    var moving by rememberSaveable(entry.sessionId) { mutableStateOf(false) }
    val project = groups.firstOrNull { it.id == entry.groupId }
    var changes by remember(entry.sessionId, project?.workingDirectory) { mutableStateOf(false) }
    var editingProject by rememberSaveable(entry.sessionId, entry.groupId) { mutableStateOf(false) }
    Box {
        ThetaIconButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.size(48.dp)) {
            Icon(
                thetaIconPainter(R.drawable.ic_session_more),
                strings.get(R.string.session_more),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.55f else 0.38f),
            )
        }
        ThetaDropdownMenu(expanded && enabled, { expanded = false }) {
            if (project != null && actions.saveProject != null) {
                ThetaMenuItem(text = { Text(strings.get(R.string.project_settings)) },
                    onClick = { expanded = false; editingProject = true })
                if (project.workingDirectory.isNotEmpty() && actions.openProjectFiles != null) {
                    ThetaMenuItem(text = { Text(strings.get(R.string.project_files)) },
                        onClick = { expanded = false; actions.openProjectFiles(project) })
                    ThetaMenuItem(text = { Text(strings.get(R.string.workspace_changes)) },
                        onClick = { expanded = false; changes = true })
                }
            }
            ThetaMenuItem(text = { Text(strings.get(R.string.session_group_move)) }, onClick = { expanded = false; moving = true })
            if (selectMultiple != null) ThetaMenuItem(text = { Text(strings.get(R.string.drawer_select_multiple)) },
                onClick = { expanded = false; selectMultiple() })
            ThetaMenuItem(text = { Text(strings.get(R.string.session_rename)) }, onClick = { expanded = false; renaming = true })
            ThetaMenuItem(text = { Text(strings.get(if (entry.pinned) R.string.session_unpin else R.string.session_pin)) },
                onClick = { expanded = false; actions.pinSession(entry.sessionId, !entry.pinned) })
            ThetaMenuItem(text = { Text(strings.get(R.string.session_export)) }, enabled = canExport, onClick = { expanded = false; actions.exportSession(entry.sessionId) })
            ThetaMenuItem(text = { Text(strings.get(R.string.chat_delete_session), color = if (canDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)) }, enabled = canDelete, onClick = { expanded = false; delete() })
        }
    }
    if (renaming) SessionRenameDialog(entry, enabled, { renaming = false }) { title ->
        actions.renameSession(entry.sessionId, title); renaming = false
    }
    if (moving) SessionGroupMove(listOf(entry), groups, enabled, actions) { moving = false }
    if (changes && project != null) {
        WorkspaceChangesSheet(WorkspaceManager.get(LocalContext.current).operations.changes, project.workingDirectory) {
            changes = false
        }
    }
    if (editingProject && project != null && actions.saveProject != null) {
        ProjectEditor(project, actions.saveProject) { editingProject = false }
    }
}

@Composable
internal fun SessionRenameDialog(entry: SessionPreview, enabled: Boolean, dismiss: () -> Unit, save: (String?) -> Unit) {
    val strings = uiStrings()
    var text by rememberSaveable(entry.sessionId) { mutableStateOf(entry.customTitle.orEmpty()) }
    val valid = text.isNotBlank() && runCatching { normalizedSessionTitle(text) }.isSuccess
    ThetaDialog(
        title = strings.get(R.string.session_rename),
        onDismissRequest = dismiss,
        confirmLabel = strings.get(R.string.session_save),
        onConfirm = { save(text) },
        confirmEnabled = enabled && valid,
        dismissLabel = strings.get(R.string.chat_close),
        onDismiss = dismiss,
        wide = true,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaTextField(text, { if (it.length <= SESSION_TITLE_LIMIT * 2) text = it },
                modifier = Modifier.fillMaxWidth(), label = { Text(strings.get(R.string.session_title)) },
                singleLine = true, isError = text.isNotEmpty() && !valid,
                supportingText = { Text(strings.get(R.string.session_title_hint, SESSION_TITLE_LIMIT)) })
            ThetaTextButton(enabled = enabled, onClick = { save(null) }) { Text(strings.get(R.string.session_title_reset)) }
        }
    }
}
