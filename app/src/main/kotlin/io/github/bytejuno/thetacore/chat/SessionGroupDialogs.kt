package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.Corner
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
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
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.tabularNums
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun SessionGroupFilters(
    state: ChatState,
    enabled: Boolean,
    select: (SessionGroupFilter) -> Unit,
    runningIds: Set<String> = emptySet(),
) {
    if (state.groups.isEmpty()) return
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val selected = state.selectedGroup
    val all = strings.get(R.string.session_group_all)
    val loose = strings.get(R.string.session_group_ungrouped)
    val count = pluralStringResource(R.plurals.group_count, state.groups.size, state.groups.size)
    val label = when (selected) {
        SessionGroupFilter.All -> all
        SessionGroupFilter.Ungrouped -> loose
        is SessionGroupFilter.Group -> state.groups.firstOrNull { it.id == selected.groupId }?.name ?: all
    }
    val showLoadedCounts = selected == SessionGroupFilter.All && !state.moreSessionsAvailable
    val groupCounts = remember(state.sessions, showLoadedCounts) {
        if (showLoadedCounts) state.sessions.groupingBy { it.groupId }.eachCount() else emptyMap()
    }
    val runningGroups = remember(state.sessions, runningIds) {
        if (runningIds.isEmpty()) emptySet()
        else state.sessions.filter { it.sessionId in runningIds }.mapNotNullTo(mutableSetOf()) { it.groupId }
    }
    val colors = MaterialTheme.colorScheme
    val pillContent: @Composable () -> Unit = {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_project_closed),
                strings.get(R.string.group_switch),
                Modifier.size(19.dp),
                tint = colors.primary,
            )
            Text(
                label,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected == SessionGroupFilter.All) {
                Text(count, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (tokens.hyper) {
            val source = remember { MutableInteractionSource() }
            WithSafeSquircle {
                Box(
                    Modifier
                        .weight(1f)
                        .hyperPressScale(enabled, source)
                        .squircleSurface(color = colors.surfaceContainerLow, cornerRadius = thetaCorner(Corner.TILE))
                        .clickable(
                            enabled = enabled,
                            role = Role.Button,
                            interactionSource = source,
                            indication = null,
                            onClick = { expanded = true },
                        ),
                ) { pillContent() }
            }
        } else {
            Surface(
                modifier = Modifier.weight(1f),
                enabled = enabled,
                onClick = { expanded = true },
                color = colors.surfaceContainerLow,
                shape = thetaShape(Corner.TILE),
            ) { pillContent() }
        }
        if (selected != SessionGroupFilter.All) {
            ThetaTextButton(enabled = enabled, onClick = { select(SessionGroupFilter.All) }) { Text(all) }
        }
    }
    if (expanded) ThetaBottomSheet(onDismissRequest = { expanded = false }, skipPartiallyExpanded = true) {
        fun choose(filter: SessionGroupFilter) {
            expanded = false
            if (filter != selected) select(filter)
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding()
            .padding(horizontal = if (tokens.hyper) 0.dp else 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.group_switch), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Text(count, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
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
