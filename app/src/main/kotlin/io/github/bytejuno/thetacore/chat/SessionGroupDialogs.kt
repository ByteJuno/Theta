package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.tabularNums
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun SessionGroupFilters(
    state: ChatState,
    enabled: Boolean,
    actions: ChatUiActions,
    runningIds: Set<String> = emptySet(),
    runningOnly: Boolean = false,
    clearRunning: () -> Unit = {},
    runningFilter: (@Composable () -> Unit)? = null,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val selected = state.selectedGroup
    val all = strings.get(R.string.session_group_all)
    val label = when (selected) {
        SessionGroupFilter.All -> strings.get(R.string.chat_drawer_groups)
        SessionGroupFilter.Ungrouped -> strings.get(R.string.session_group_ungrouped)
        is SessionGroupFilter.Group -> state.groups.firstOrNull { it.id == selected.groupId }?.name
            ?: strings.get(R.string.chat_drawer_groups)
    }
    val colors = MaterialTheme.colorScheme
    val isAll = selected == SessionGroupFilter.All && !runningOnly
    var creating by rememberSaveable { mutableStateOf(false) }
    fun choose(filter: SessionGroupFilter) {
        clearRunning()
        if (filter != selected) actions.selectGroup(filter)
    }
    SessionGroupManager(state.groups, enabled, actions) { manage ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clip(CircleShape).semantics { this.selected = isAll }
                .clickable(enabled = enabled, role = Role.Button) { choose(SessionGroupFilter.All) }
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.Center) {
                Text(all, Modifier.background(if (isAll) colors.primary.copy(alpha = .09f) else Color.Transparent, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge,
                    color = if (isAll) colors.primary else colors.onSurfaceVariant, maxLines = 1)
            }
            if (runningFilter != null) Box(Modifier.weight(1.25f)) { runningFilter() }
            val source = remember { MutableInteractionSource() }
            val tint = if (selected == SessionGroupFilter.All) colors.onSurfaceVariant else colors.primary
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                Row(Modifier.hyperPressScale(enabled, source).clip(CircleShape)
                    .clickable(enabled = enabled, role = Role.Button, interactionSource = source,
                        indication = if (tokens.hyper) null else ripple()) { expanded = true }
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(painterResource(R.drawable.ic_project_closed), strings.get(R.string.group_switch),
                        Modifier.size(17.dp), tint = tint)
                    Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge,
                        color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(14.dp), tint = tint)
                }
            }
        }
        if (expanded) GroupPickerSheet(state, enabled, ::choose, runningIds,
            dismiss = { expanded = false }, manage = { expanded = false; manage() },
            create = { expanded = false; creating = true })
        if (creating) GroupNameDialog(state.groups, null, enabled && state.groups.size < SESSION_GROUP_LIMIT,
            R.string.session_group_create, dismiss = { creating = false }) { name ->
            actions.createGroup(name, emptySet())
            creating = false
        }
    }
}

@Composable
private fun GroupPickerSheet(state: ChatState, enabled: Boolean, select: (SessionGroupFilter) -> Unit,
    runningIds: Set<String>, dismiss: () -> Unit, manage: () -> Unit, create: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val selected = state.selectedGroup
    val all = strings.get(R.string.session_group_all)
    val loose = strings.get(R.string.session_group_ungrouped)
    val showLoadedCounts = selected == SessionGroupFilter.All && !state.moreSessionsAvailable
    val groupCounts = remember(state.sessions, showLoadedCounts) {
        if (showLoadedCounts) state.sessions.groupingBy { it.groupId }.eachCount() else emptyMap()
    }
    val runningGroups = remember(state.sessions, runningIds) {
        state.sessions.filter { it.sessionId in runningIds }.mapNotNullTo(mutableSetOf()) { it.groupId }
    }
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        fun choose(filter: SessionGroupFilter) { dismiss(); select(filter) }
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.drawer_my_groups), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (state.groups.isNotEmpty()) ThetaTextButton(onClick = manage, enabled = enabled) {
                    Text(strings.get(R.string.drawer_manage_groups))
                }
            }
            GroupDirectory(state.groups, shortcuts = {
                ChatChoiceRow(all, selected == SessionGroupFilter.All, enabled) { choose(SessionGroupFilter.All) }
                ChatChoiceRow(loose, selected == SessionGroupFilter.Ungrouped, enabled) { choose(SessionGroupFilter.Ungrouped) }
                io.github.bytejuno.thetacore.ui.theme.ThetaDivider(color = colors.outlineVariant)
            }) { group ->
                val filter = SessionGroupFilter.Group(group.id)
                val itemCount = groupCounts[group.id] ?: 0
                val hasRunning = group.id in runningGroups
                ChatChoiceRow(
                    name = group.name,
                    selected = selected == filter,
                    enabled = enabled,
                    trailing = if (hasRunning || itemCount > 0) {
                        {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (hasRunning) {
                                    Box(Modifier.size(6.dp).background(colors.primary, CircleShape))
                                }
                                if (itemCount > 0) {
                                    Text(
                                        itemCount.toString(),
                                        style = MaterialTheme.typography.labelSmall.tabularNums(),
                                        color = if (hasRunning) colors.primary else colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    } else null,
                ) { choose(filter) }
            }
            io.github.bytejuno.thetacore.ui.theme.ThetaDivider(color = colors.outlineVariant)
            ThetaTextButton(onClick = create, enabled = enabled && state.groups.size < SESSION_GROUP_LIMIT,
                modifier = Modifier.fillMaxWidth()) {
                Icon(painterResource(R.drawable.ic_chat_new), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.get(R.string.session_group_create))
            }
            if (state.groups.size >= SESSION_GROUP_LIMIT) Text(strings.get(R.string.session_group_limit),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ColumnScope.GroupDirectory(
    groups: List<SessionGroup>,
    shortcuts: (@Composable () -> Unit)? = null,
    row: @Composable (SessionGroup) -> Unit,
) = ChatChoiceDirectory(groups, SessionGroup::id, SessionGroup::name,
    R.string.group_search, R.string.group_no_match, shortcuts, row)

@Composable
internal fun SessionGroupManager(groups: List<SessionGroup>, enabled: Boolean, actions: ChatUiActions,
    trigger: (@Composable (() -> Unit) -> Unit)? = null) {
    val strings = uiStrings()
    var managing by rememberSaveable { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var projectId by rememberSaveable { mutableStateOf<String?>(null) }
    val project = groups.find { it.id == projectId }
    val editing = groups.find { it.id == editingId }
    val deleting = groups.find { it.id == deletingId }
    if (trigger != null) trigger { managing = true }
    else ThetaIconButton(onClick = { managing = true }, enabled = enabled) {
        Icon(painterResource(R.drawable.ic_project_closed), strings.get(R.string.session_group_manage))
    }
    if (!managing) return
    when {
        project != null && actions.saveProject != null ->
            ProjectEditor(project, actions.saveProject) { projectId = null }
        creating || editing != null -> GroupNameDialog(groups, editing, enabled,
            if (editing == null) R.string.session_group_create else R.string.session_group_rename,
            dismiss = { creating = false; editingId = null }) { name ->
            if (editing == null) actions.createGroup(name, emptySet()) else actions.renameGroup(editing.id, name)
            creating = false
            editingId = null
        }
        deleting != null -> ThetaConfirmDialog(
            title = strings.get(R.string.session_group_delete),
            message = strings.get(if (deleting.instructions.isEmpty()) R.string.session_group_delete_message
                else R.string.project_delete_message, deleting.name),
            confirmLabel = strings.get(R.string.session_group_delete),
            dismissLabel = strings.get(R.string.chat_close),
            confirmEnabled = enabled,
            destructive = true,
            onConfirm = {
                actions.deleteGroup(deleting.id)
                deletingId = null
                managing = false
            },
            onDismiss = { deletingId = null },
        )
        else -> ThetaDialog(
            title = strings.get(R.string.session_group_manage),
            onDismissRequest = { managing = false },
            confirmLabel = strings.get(R.string.session_group_create),
            onConfirm = { creating = true },
            confirmEnabled = enabled && groups.size < SESSION_GROUP_LIMIT,
            dismissLabel = strings.get(R.string.chat_close),
            onDismiss = { managing = false },
        ) {
            if (groups.isEmpty()) Text(strings.get(R.string.group_create_hint))
            if (groups.size >= SESSION_GROUP_LIMIT) Text(strings.get(R.string.session_group_limit))
            GroupDirectory(groups) { group ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ThetaTextButton(onClick = { editingId = group.id }, enabled = enabled, modifier = Modifier.weight(1f)) {
                        Text(group.name, Modifier.fillMaxWidth(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (actions.saveProject != null) {
                        ThetaIconButton(onClick = { projectId = group.id }, enabled = enabled) {
                            val configured = group.instructions.isNotBlank() || group.workingDirectory.isNotEmpty()
                            Icon(painterResource(R.drawable.ic_chat_edit),
                                strings.get(if (configured) R.string.project_edit_named else R.string.project_add_named, group.name),
                                tint = if (configured) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    ThetaIconButton(onClick = { deletingId = group.id }, enabled = enabled) {
                        Icon(painterResource(R.drawable.ic_chat_delete), strings.get(R.string.session_group_delete_named, group.name))
                    }
                }
            }
        }
    }
}

@Composable
internal fun SessionGroupMove(entries: List<SessionPreview>, groups: List<SessionGroup>, enabled: Boolean,
    actions: ChatUiActions, onMoved: () -> Unit = {}, dismiss: () -> Unit) {
    val strings = uiStrings()
    val ids = remember(entries) { entries.mapTo(linkedSetOf()) { it.sessionId } }
    fun inGroup(id: String?) = entries.all { it.groupId == id }
    var creating by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf(String()) }
    val valid = validGroupName(name, groups, null)
    ThetaDialog(
        title = strings.get(R.string.session_group_move),
        onDismissRequest = dismiss,
        confirmLabel = strings.get(if (creating) R.string.session_save else R.string.session_group_create_move),
        onConfirm = {
            if (creating) {
                actions.createGroup(name, ids)
                onMoved()
                dismiss()
            } else creating = true
        },
        confirmEnabled = enabled && groups.size < SESSION_GROUP_LIMIT && (!creating || valid),
        dismissLabel = strings.get(R.string.chat_close),
        onDismiss = dismiss,
        wide = true,
    ) {
        if (creating) {
            GroupNameField(name, valid) { name = it }
        } else {
            fun move(id: String?) {
                if (!inGroup(id)) actions.assignSessionGroup(ids, id)
                onMoved()
                dismiss()
            }
            if (groups.size >= SESSION_GROUP_LIMIT) Text(strings.get(R.string.session_group_limit))
            GroupDirectory(groups, shortcuts = {
                ChatChoiceRow(strings.get(R.string.session_group_ungrouped), inGroup(null), enabled) { move(null) }
            }) { group ->
                ChatChoiceRow(group.name, inGroup(group.id), enabled) { move(group.id) }
            }
        }
    }
}

@Composable
private fun GroupNameDialog(groups: List<SessionGroup>, editing: SessionGroup?, enabled: Boolean, title: Int,
    dismiss: () -> Unit, save: (String) -> Unit) {
    val strings = uiStrings()
    var text by rememberSaveable(editing?.id) { mutableStateOf(editing?.name.orEmpty()) }
    val valid = validGroupName(text, groups, editing)
    ThetaDialog(
        title = strings.get(title),
        onDismissRequest = dismiss,
        confirmLabel = strings.get(R.string.session_save),
        onConfirm = { save(text) },
        confirmEnabled = enabled && valid,
        dismissLabel = strings.get(R.string.chat_close),
        onDismiss = dismiss,
        wide = true,
    ) {
        GroupNameField(text, valid) { text = it }
    }
}

private fun validGroupName(text: String, groups: List<SessionGroup>, editing: SessionGroup?): Boolean {
    val normalized = runCatching { normalizedSessionGroupName(text) }.getOrNull() ?: return false
    return groups.none { it.id != editing?.id && it.name.equals(normalized, true) }
}

@Composable
private fun GroupNameField(text: String, valid: Boolean, change: (String) -> Unit) {
    val strings = uiStrings()
    ThetaTextField(text, onValueChange = change, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(strings.get(R.string.session_group_name)) }, isError = text.isNotEmpty() && !valid,
        supportingText = { Text(strings.get(R.string.session_group_invalid)) })
}
