package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.agent.ledger.SESSION_TITLE_LIMIT
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.ledger.normalizedSessionTitle

@Composable
internal fun ChatSessionMenu(entry: SessionPreview, enabled: Boolean, actions: ChatUiActions,
    groups: List<SessionGroup> = emptyList(), delete: () -> Unit) {
    val strings = uiStrings()
    var expanded by remember { mutableStateOf(false) }
    var renaming by rememberSaveable(entry.sessionId) { mutableStateOf(false) }
    var moving by rememberSaveable(entry.sessionId) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_session_more), strings.get(R.string.session_more))
        }
        ThetaPageWindow { DropdownMenu(expanded && enabled, { expanded = false }) {
            DropdownMenuItem(text = { Text(strings.get(R.string.session_group_move)) }, onClick = { expanded = false; moving = true })
            DropdownMenuItem(text = { Text(strings.get(R.string.session_rename)) }, onClick = { expanded = false; renaming = true })
            DropdownMenuItem(text = { Text(strings.get(if (entry.pinned) R.string.session_unpin else R.string.session_pin)) },
                onClick = { expanded = false; actions.pinSession(entry.sessionId, !entry.pinned) })
            DropdownMenuItem(text = { Text(strings.get(R.string.session_export)) }, onClick = { expanded = false; actions.exportSession(entry.sessionId) })
            DropdownMenuItem(text = { Text(strings.get(R.string.chat_delete_session)) }, onClick = { expanded = false; delete() })
        } }
    }
    if (renaming) SessionRenameDialog(entry, enabled, { renaming = false }) { title ->
        actions.renameSession(entry.sessionId, title); renaming = false
    }
    if (moving) SessionGroupMove(entry, groups, enabled, actions) { moving = false }
}

@Composable
internal fun SessionRenameDialog(entry: SessionPreview, enabled: Boolean, dismiss: () -> Unit, save: (String?) -> Unit) {
    val strings = uiStrings()
    var text by rememberSaveable(entry.sessionId) { mutableStateOf(entry.customTitle.orEmpty()) }
    val valid = text.isNotBlank() && runCatching { normalizedSessionTitle(text) }.isSuccess
    ThetaPageWindow { AlertDialog(onDismissRequest = dismiss, modifier = Modifier.fillMaxWidth(0.92f).widthIn(max = 560.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false), title = { Text(strings.get(R.string.session_rename)) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(text, { if (it.length <= SESSION_TITLE_LIMIT * 2) text = it },
                modifier = Modifier.fillMaxWidth(), label = { Text(strings.get(R.string.session_title)) },
                singleLine = true, isError = !valid,
                supportingText = { Text(strings.get(R.string.session_title_hint, SESSION_TITLE_LIMIT)) })
            TextButton(enabled = enabled, onClick = { save(null) }) { Text(strings.get(R.string.session_title_reset)) }
        }
    }, confirmButton = { TextButton(enabled = enabled && valid, onClick = { save(text) }) { Text(strings.get(R.string.session_save)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(strings.get(R.string.chat_close)) } }) }
}
