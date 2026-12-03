package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun SessionGroupFilters(state: ChatState, enabled: Boolean, select: (SessionGroupFilter) -> Unit) {
    if (state.groups.isEmpty()) return
    val strings = uiStrings()
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val choices = listOf(SessionGroupFilter.All to strings.get(R.string.session_group_all),
            SessionGroupFilter.Ungrouped to strings.get(R.string.session_group_ungrouped)) +
            state.groups.map { SessionGroupFilter.Group(it.id) to it.name }
        choices.forEach { (filter, name) ->
            FilterChip(selected = state.selectedGroup == filter, enabled = enabled,
                onClick = { select(filter) }, border = null, shape = CircleShape,
                label = { Text(name, Modifier.widthIn(max = 200.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
    }
}

@Composable
internal fun SessionGroupManager(groups: List<SessionGroup>, enabled: Boolean, actions: ChatUiActions) {
    val strings = uiStrings()
    var managing by rememberSaveable { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = groups.find { it.id == editingId }
    val deleting = groups.find { it.id == deletingId }
    IconButton(onClick = { managing = true }, enabled = enabled) {
        Icon(painterResource(R.drawable.ic_session_groups), strings.get(R.string.session_group_manage))
    }
    if (!managing) return
    when {
        creating || editing != null -> GroupNameDialog(groups, editing, enabled,
            if (editing == null) R.string.session_group_create else R.string.session_group_rename,
            dismiss = { creating = false; editingId = null }) { name ->
            if (editing == null) actions.createGroup(name, null) else actions.renameGroup(editing.id, name)
            creating = false
            editingId = null
        }
        deleting != null -> ThetaPageWindow { AlertDialog(onDismissRequest = { deletingId = null },
            title = { Text(strings.get(R.string.session_group_delete)) },
            text = { Text(strings.get(R.string.session_group_delete_message, deleting.name)) },
            confirmButton = { TextButton(enabled = enabled, onClick = {
                actions.deleteGroup(deleting.id)
                deletingId = null
                managing = false
            }) { Text(strings.get(R.string.session_group_delete)) } },
            dismissButton = { GroupClose { deletingId = null } }) }
        else -> ThetaPageWindow { AlertDialog(onDismissRequest = { managing = false },
            title = { Text(strings.get(R.string.session_group_manage)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                groups.forEach { group ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { editingId = group.id }, enabled = enabled, modifier = Modifier.weight(1f)) {
                            Text(group.name, Modifier.fillMaxWidth(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { deletingId = group.id }, enabled = enabled) {
                            Icon(painterResource(R.drawable.ic_chat_delete), strings.get(R.string.session_group_delete_named, group.name))
                        }
                    }
                }
                if (groups.size >= SESSION_GROUP_LIMIT) Text(strings.get(R.string.session_group_limit))
            } },
            confirmButton = { TextButton(enabled = enabled && groups.size < SESSION_GROUP_LIMIT,
                onClick = { creating = true }) { Text(strings.get(R.string.session_group_create)) } },
            dismissButton = { GroupClose { managing = false } }) }
    }
}

@Composable
internal fun SessionGroupMove(entry: SessionPreview, groups: List<SessionGroup>, enabled: Boolean,
    actions: ChatUiActions, dismiss: () -> Unit) {
    val strings = uiStrings()
    var creating by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    val valid = validGroupName(name, groups, null)
    ThetaPageWindow { AlertDialog(onDismissRequest = dismiss, modifier = Modifier.fillMaxWidth(.92f).widthIn(max = 560.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(strings.get(R.string.session_group_move)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            if (creating) {
                GroupNameField(name, valid) { name = it }
            } else {
                val choices = listOf(null to strings.get(R.string.session_group_ungrouped)) + groups.map { it.id to it.name }
                choices.forEach { (id, name) ->
                    val selected = entry.groupId == id
                    Row(Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton,
                        onClick = { actions.assignSessionGroup(entry.sessionId, id); dismiss() }).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        RadioButton(selected, onClick = null, enabled = enabled)
                        Text(name)
                    }
                }
                if (groups.size >= SESSION_GROUP_LIMIT) Text(strings.get(R.string.session_group_limit))
            }
        } }, confirmButton = { TextButton(enabled = enabled && groups.size < SESSION_GROUP_LIMIT && (!creating || valid),
            onClick = {
                if (creating) {
                    actions.createGroup(name, entry.sessionId)
                    dismiss()
                } else creating = true
            }) { Text(strings.get(if (creating) R.string.session_save else R.string.session_group_create_move)) } },
        dismissButton = { GroupClose(dismiss) }) }
}

@Composable
private fun GroupNameDialog(groups: List<SessionGroup>, editing: SessionGroup?, enabled: Boolean, title: Int,
    dismiss: () -> Unit, save: (String) -> Unit) {
    val strings = uiStrings()
    var text by rememberSaveable(editing?.id) { mutableStateOf(editing?.name.orEmpty()) }
    val valid = validGroupName(text, groups, editing)
    ThetaPageWindow { AlertDialog(onDismissRequest = dismiss, modifier = Modifier.fillMaxWidth(.92f).widthIn(max = 560.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false), title = { Text(strings.get(title)) },
        text = { GroupNameField(text, valid) { text = it } },
        confirmButton = { TextButton(enabled = enabled && valid, onClick = { save(text) }) {
            Text(strings.get(R.string.session_save))
        } }, dismissButton = { GroupClose(dismiss) }) }
}

private fun validGroupName(text: String, groups: List<SessionGroup>, editing: SessionGroup?): Boolean {
    val normalized = runCatching { normalizedSessionGroupName(text) }.getOrNull() ?: return false
    return groups.none { it.id != editing?.id && it.name.equals(normalized, true) }
}

@Composable
private fun GroupNameField(text: String, valid: Boolean, change: (String) -> Unit) {
    val strings = uiStrings()
    OutlinedTextField(text, onValueChange = change, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(strings.get(R.string.session_group_name)) }, isError = text.isNotEmpty() && !valid,
        supportingText = { Text(strings.get(R.string.session_group_invalid)) })
}

@Composable
private fun GroupClose(close: () -> Unit) {
    val label = uiStrings().get(R.string.chat_close)
    TextButton(onClick = close) { Text(label) }
}
