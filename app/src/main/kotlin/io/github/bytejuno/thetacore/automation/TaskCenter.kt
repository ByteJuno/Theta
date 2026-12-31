package io.github.bytejuno.thetacore.automation

import androidx.compose.animation.animateContentSize
import io.github.bytejuno.thetacore.ui.theme.thetaContentSizeSpec
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Info

internal class TaskControls(
    val add: (TaskPreset?) -> Unit,
    val edit: (ScheduledTask) -> Unit,
    val toggle: (ScheduledTask, Boolean) -> Unit,
    val trial: (ScheduledTask) -> Unit,
    val delete: (ScheduledTask) -> Unit,
    val result: (String) -> Unit,
    val stop: (ScheduledTask) -> Unit,
    val saveNotebook: suspend (ScheduledTask, TaskNotebook) -> Boolean = { _, _ -> false },
    val archive: ReadTaskArchive? = null,
    val followUp: ((String) -> Unit)? = null,
    val deleteArchive: ((String) -> Unit)? = null,
    val groupNames: Map<String, String> = emptyMap(),
)

@Composable
internal fun TaskCenter(book: TaskBook?, busy: Boolean, error: Int?, feedback: Int?,
    back: () -> Unit, controls: TaskControls, createdId: String? = null, onCreatedShown: () -> Unit = {},
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf(String()) }
    var filter by rememberSaveable { mutableStateOf(TaskScope.ALL) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var templates by rememberSaveable { mutableStateOf(false) }
    val tasks = book?.tasks.orEmpty()
    var showHealth by rememberSaveable { mutableStateOf(false) }
    var showArchive by rememberSaveable { mutableStateOf(false) }
    if (createdId != null && tasks.any { it.id == createdId }) {
        LaunchedEffect(createdId) {
            selectedId = createdId
            templates = false
            onCreatedShown()
        }
    }
    val selected = tasks.firstOrNull { it.id == selectedId }
    var lastSelected by remember { mutableStateOf<ScheduledTask?>(null) }
    SideEffect { if (selected != null) lastSelected = selected }
    if (book != null && selectedId != null && selected == null) {
        LaunchedEffect(selectedId) { selectedId = null }
    }
    val visible = remember(tasks, filter, query) { tasks.directory(filter, query) }
    val canAdd = !busy && book != null && tasks.size < 100
    val reset: () -> Unit = {
        query = String()
        filter = TaskScope.ALL
        list.requestScrollToItem(0)
        focus.clearFocus()
    }
    val route: TaskCenterRoute = selected?.let { TaskCenterRoute.Detail(it.id) } ?: TaskCenterRoute.List
    ThetaSubpageTransition(
        targetState = route,
        depthOf = { if (it is TaskCenterRoute.List) 0 else 1 },
    ) { activeRoute ->
        if (activeRoute is TaskCenterRoute.Detail) {
            val shownTask = tasks.firstOrNull { it.id == activeRoute.id }
                ?: lastSelected?.takeIf { it.id == activeRoute.id }
            if (shownTask != null) {
                TaskDetails(shownTask, busy, controls, error, feedback) { selectedId = null }
            }
        } else {
            if (showHealth) TaskHealthSheet(tasks) { showHealth = false }
            if (showArchive && controls.archive != null) {
                TaskArchiveSheet(controls.archive, null, null, false, controls.result, { showArchive = false }, refresh = book,
                    groupNames = controls.groupNames, onFollowUp = controls.followUp, onDeleteItem = controls.deleteArchive)
            }
            ToolsPage(strings.get(R.string.automation_title), back, actions = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (controls.archive != null) SettingsHeaderIconAction(
                symbol = MiuixIcons.Symbol.File,
                fallbackDrawable = R.drawable.ic_task_archive,
                description = strings.get(R.string.task_archive_title),
            ) { showArchive = true }
            SettingsHeaderIconAction(
                symbol = MiuixIcons.Symbol.Info,
                fallbackDrawable = R.drawable.ic_settings_background,
                description = strings.get(R.string.task_health_title),
            ) { showHealth = true }
            if (tasks.isNotEmpty()) AddAction(R.string.automation_add, canAdd) { controls.add(null) }
        }
    }) {
        val sidePadding = settingsContentInset()
        if (busy || book == null && error == null) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (error != null) TaskMessage(error, null)
        if (tasks.isNotEmpty()) {
            ThetaSearchField(query, { query = it; list.requestScrollToItem(0) }, strings.get(R.string.task_center_search),
                Modifier.padding(horizontal = sidePadding, vertical = 6.dp),
                onClear = { query = String(); list.requestScrollToItem(0); focus.clearFocus() })
        }
        LazyColumn(Modifier.fillMaxSize(), state = list,
            contentPadding = settingsPagePadding(),
            verticalArrangement = Arrangement.spacedBy(SettingsGroupSpacing)) {
            item {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (book?.recovered == true) SettingsHintText(strings.get(R.string.automation_recovered))
                    if (error == null) TaskMessage(null, feedback)
                    if (tasks.isNotEmpty()) {
                        FlowRow(Modifier.fillMaxWidth().padding(start = 6.dp), horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically) {
                            Text(strings.get(R.string.task_center_overview, tasks.count { it.enabled }, tasks.size),
                                style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                            ThetaTextButton({ templates = !templates }, enabled = canAdd) {
                                Text(strings.get(R.string.task_center_templates))
                                ThetaExpandChevron(templates)
                            }
                        }
                        SettingsFilterBar(TaskScope.entries, filter, { strings.get(it.title) }) { scope ->
                            filter = scope
                            focus.clearFocus()
                            list.requestScrollToItem(0)
                        }
                    }
                }
            }
            if (book != null && tasks.isEmpty()) item {
                SettingsEmptyStateCard(R.drawable.ic_settings_automation,
                    strings.get(R.string.settings_automation_empty_title), strings.get(R.string.settings_automation_empty_hint),
                    strings.get(R.string.automation_add), canAdd, { controls.add(null) })
            }
            if (book != null && (tasks.isEmpty() || templates)) item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (tasks.isEmpty()) SettingsSectionTitle(strings.get(R.string.task_center_templates))
                    SettingsCard {
                        TaskPreset.entries.forEachIndexed { index, preset ->
                            if (index != 0) SettingsCardDivider()
                            Row(Modifier.fillMaxWidth().clickable(enabled = canAdd) { controls.add(preset) }
                                .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(strings.get(preset.title), style = MaterialTheme.typography.titleMedium)
                                    Text(strings.get(preset.prompt), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                                Text(preset.time, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelLarge,
                                    color = colors.primary)
                            }
                        }
                    }
                }
            }
            if (tasks.isNotEmpty() && visible.isEmpty()) item {
                SettingsEmptyStateCard(R.drawable.ic_chat_search, strings.get(R.string.task_center_empty),
                    strings.get(R.string.task_center_search), strings.get(R.string.task_center_reset), onAction = reset)
            }
            items(visible, key = { it.id }) { task ->
                TaskRow(task, busy, controls) { focus.clearFocus(); selectedId = task.id }
            }
        }
    }
        }
    }
}

@Composable
private fun TaskMessage(error: Int?, feedback: Int?) {
    val colors = MaterialTheme.colorScheme
    val text = error ?: feedback ?: return
    Text(uiStrings().get(text), Modifier.padding(horizontal = settingsContentInset()), style = MaterialTheme.typography.bodySmall,
        color = if (error != null) colors.error else colors.primary)
}

@Composable
private fun TaskScheduleLine(task: ScheduledTask) {
    val style = MaterialTheme.typography.bodySmall.tabularNums()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(task.scheduleOrTriggerLabel(uiStrings()), style = style, color = muted)
        if (!task.isEventDriven) Text(task.schedule.zone, style = style, color = muted)
    }
}

@Composable
private fun TaskRow(task: ScheduledTask, busy: Boolean, controls: TaskControls, open: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val label = strings.get(R.string.task_center_toggle, task.name)
    SettingsCard {
        Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(task.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(strings.get(task.shortStatus()), style = MaterialTheme.typography.labelMedium, color = when {
                            task.needsReview -> colors.error
                            task.enabled || task.inProgress -> colors.primary
                            else -> colors.onSurfaceVariant
                        })
                        Text(task.activeModel?.model ?: if (task.followDefault) strings.get(R.string.task_route_follow) else task.model.modelId,
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                ThetaSwitch(task.enabled, { controls.toggle(task, it) }, enabled = !busy && !task.expired &&
                    !task.notebookNeedsReview && (!task.inProgress || task.enabled),
                    modifier = Modifier.semantics { contentDescription = label })
            }
            TaskScheduleLine(task)
            if (task.expired) Text(strings.get(R.string.task_center_expired), style = MaterialTheme.typography.bodySmall, color = colors.error)
            if (!task.isEventDriven && task.enabled) task.nextAt?.let {
                Text(strings.get(R.string.automation_next, formattedInstant(it, task.schedule.zone, includeZone = false)),
                    style = MaterialTheme.typography.bodySmall.tabularNums(), color = colors.onSurfaceVariant)
            }
            val rowTrigger = task.trigger
            if (rowTrigger != null && (task.triggerCount > 0 || rowTrigger.maxTriggers != null)) {
                Text(
                    if (rowTrigger.maxTriggers != null) strings.get(R.string.task_event_count_capped, task.triggerCount, rowTrigger.maxTriggers)
                    else strings.get(R.string.task_event_count_unlimited, task.triggerCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            if (task.summary.isNotBlank()) Text(taskPreview(task.summary), Modifier.animateContentSize(thetaContentSizeSpec(LocalThetaThemeTokens.current.uiStyle)),
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        }
    }
}

@Composable
private fun TaskDetails(task: ScheduledTask, busy: Boolean, controls: TaskControls, error: Int?, feedback: Int?, back: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val editable = !busy && !task.inProgress
    val expired = task.expired
    var history by rememberSaveable(task.id) { mutableStateOf(false) }
    var showArchive by rememberSaveable(task.id) { mutableStateOf(false) }
    if (showArchive && controls.archive != null) {
        TaskArchiveSheet(controls.archive, task.id, task.name, false, controls.result, { showArchive = false }, refresh = task,
            groupNames = controls.groupNames, onFollowUp = controls.followUp, onDeleteItem = controls.deleteArchive)
    }
    var notebook by rememberSaveable(task.id) { mutableStateOf(false) }
    val detailRoute = when {
        notebook -> TaskDetailRoute.NOTEBOOK
        history -> TaskDetailRoute.HISTORY
        else -> TaskDetailRoute.OVERVIEW
    }
    ThetaSubpageTransition(
        targetState = detailRoute,
        depthOf = { if (it == TaskDetailRoute.OVERVIEW) 0 else 1 },
    ) { activeRoute ->
        when (activeRoute) {
            TaskDetailRoute.NOTEBOOK -> TaskNotebookScreen(task, controls.saveNotebook) { notebook = false }
            TaskDetailRoute.HISTORY -> TaskHistory(task, controls.result) { history = false }
            TaskDetailRoute.OVERVIEW -> SettingsPage(strings.get(R.string.task_center_detail), back, headerAction = {
        ItemMenu(strings.get(R.string.item_actions, task.name), listOf(
            ItemAction(R.string.automation_edit, editable) { controls.edit(task) },
            ItemAction(R.string.automation_delete, !busy) { controls.delete(task) },
        ))
    }) {
        TaskMessage(error, feedback)
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(task.name, style = MaterialTheme.typography.titleLarge)
                TaskScheduleLine(task)
                task.schedule.quiet?.let {
                    Text(strings.get(R.string.task_timing_quiet_label, it.start, it.end),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                val detailTrigger = task.trigger
                if (detailTrigger != null) {
                    if (detailTrigger.cooldownMinutes > 0) {
                        Text(strings.get(R.string.task_event_cooldown_detail, detailTrigger.cooldownMinutes),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (task.triggerCount > 0 || detailTrigger.maxTriggers != null) {
                        Text(
                            if (detailTrigger.maxTriggers != null) strings.get(R.string.task_event_count_capped, task.triggerCount, detailTrigger.maxTriggers)
                            else strings.get(R.string.task_event_count_unlimited, task.triggerCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                } else {
                    val delayRule = task.schedule.catchUpMinutes?.takeIf { it > 0 }?.let {
                        strings.get(R.string.task_timing_window_label, it)
                    } ?: strings.get(task.schedule.latePolicy().label)
                    Text(strings.get(R.string.task_center_run_info, strings.get(R.string.task_timing_delay), delayRule),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (task.enabled) task.nextAt?.let {
                        Text(strings.get(R.string.automation_next, formattedInstant(it, task.schedule.zone, includeZone = false)),
                            style = MaterialTheme.typography.bodyMedium.tabularNums())
                    }
                }
                if (expired) Text(strings.get(R.string.task_center_expired), color = colors.error)
                val model = if (task.followDefault) strings.get(R.string.task_route_follow) else task.model.modelId
                val effort = task.reasoning
                Text(if (effort == io.github.bytejuno.thetacore.provider.QuickModelChoice.CONFIGURED) model else
                    strings.get(R.string.task_center_run_info, model, strings.taskEffort(effort)),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                Text(strings.get(R.string.task_center_run_info, strings.get(R.string.task_center_delivery), strings.get(task.delivery.title)),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (task.toolScope.groups != null) {
                    Text(strings.get(R.string.task_center_run_info, strings.get(R.string.task_tools_title), task.toolScope.summary(strings)),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                task.groupId?.let { gid -> controls.groupNames[gid] }?.let { groupName ->
                    Text(strings.get(R.string.task_center_run_info, strings.get(R.string.task_group_label), groupName),
                        style = MaterialTheme.typography.bodySmall, color = colors.primary)
                }
                if (task.reuseSession) {
                    Text(strings.get(R.string.task_reuse_session),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                } else {
                    val retentionText = if (task.retentionLimit == 0) strings.get(R.string.task_retention_unlimited)
                    else strings.get(R.string.task_retention_count, task.retentionLimit)
                    Text(strings.get(R.string.task_center_run_info, strings.get(R.string.task_retention_label), retentionText),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            SettingsCardDivider()
            SettingsSwitchRow(strings.get(R.string.automation_enabled), task.enabled, { controls.toggle(task, it) },
                enabled = !busy && !expired && !task.notebookNeedsReview && (task.enabled || !task.inProgress))
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (task.inProgress) {
                val label = when {
                    task.stopRequested -> R.string.task_stop_requested
                    task.activeToken == null -> R.string.task_stop_pending
                    task.enabled -> R.string.task_stop_pause
                    else -> R.string.task_stop_running
                }
                ThetaPrimaryButton({ controls.stop(task) }, enabled = !busy && !task.stopRequested) { Text(strings.get(label)) }
            } else {
                ThetaPrimaryButton({ controls.trial(task) }, enabled = editable && !task.notebookNeedsReview) {
                    Text(strings.get(R.string.automation_trial))
                }
            }
            ThetaSecondaryButton({ controls.edit(task) }, enabled = editable) { Text(strings.get(R.string.automation_edit)) }
        }
        if (!task.isEventDriven && task.schedule.exactWakeup) TaskAlarmAccess(selected = true)
        task.trigger?.let { TaskEventPermissionCard(it.kind) }
        if (task.notebookNeedsReview) SettingsHintText(strings.get(R.string.task_notebook_damaged))
        SettingsSectionTitle(strings.get(R.string.task_center_last_result))
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(strings.get(when {
                    task.inProgress -> task.shortStatus()
                    task.status == ScheduledStatus.READY && task.lastAt == null -> R.string.task_center_never_run
                    task.enabled && task.needsReview -> task.status.runLabel()
                    else -> scheduledStatusLabel(task.status)
                }),
                    color = if (task.needsReview && !task.inProgress) colors.error else colors.onSurface)
                val requested = if (task.inProgress) task.activeModel else task.runs.firstOrNull()?.requested
                requested?.let { Text(it.label(strings), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
                task.lastAt?.let { Text(strings.get(R.string.automation_last, formattedInstant(it, task.schedule.zone)),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
                if (task.summary.isNotBlank()) {
                    var expanded by rememberSaveable(task.id, task.lastAt) { mutableStateOf(false) }
                    var truncated by remember(task.summary) { mutableStateOf(false) }
                    SelectionContainer {
                        Text(taskPreview(task.summary), Modifier.animateContentSize(thetaContentSizeSpec(LocalThetaThemeTokens.current.uiStyle)),
                            maxLines = if (expanded) Int.MAX_VALUE else 5, overflow = TextOverflow.Ellipsis,
                            onTextLayout = { if (!expanded) truncated = it.hasVisualOverflow })
                    }
                    if (truncated || expanded) ThetaTextButton({ expanded = !expanded }) {
                        Text(strings.get(if (expanded) R.string.chat_nav_collapse_message else R.string.chat_nav_expand_message))
                    }
                }
                task.sessionId?.let { session ->
                    ThetaTextButton({ controls.result(session) }) { Text(strings.get(R.string.automation_result)) }
                }
            }
            val count = task.completedRuns().size + if (task.activeToken != null) 1 else 0
            if (count > 0) {
                SettingsCardDivider()
                SettingsLink(strings.get(R.string.task_center_history), strings.get(R.string.task_center_run_count, count)) {
                    history = true
                }
            }
        }
        SettingsCard {
            if (controls.archive != null) {
                SettingsLink(strings.get(R.string.task_archive_title), strings.get(
                    if (task.channel) R.string.task_archive_channel else R.string.task_archive_isolated)) { showArchive = true }
                SettingsCardDivider()
            }
            val summary = task.notebook.note.ifBlank { task.notebook.result }.take(120).dropLastWhile { it.isHighSurrogate() }
            SettingsLink(strings.get(R.string.task_notebook_title), summary.ifBlank {
                strings.get(if (task.notebook.carryResult) R.string.task_notebook_enabled else R.string.task_notebook_empty)
            }, enabled = !busy) { notebook = true }
        }
        SettingsSectionTitle(strings.get(R.string.automation_prompt))
        SettingsCard { SelectionContainer { Text(task.prompt, Modifier.fillMaxWidth().padding(16.dp)) } }
    }
        }
    }
}

private sealed interface TaskCenterRoute {
    data object List : TaskCenterRoute
    data class Detail(val id: String) : TaskCenterRoute
}

private enum class TaskDetailRoute { OVERVIEW, NOTEBOOK, HISTORY }
