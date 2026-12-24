package io.github.bytejuno.thetacore.automation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun TaskHistory(task: ScheduledTask, open: (String) -> Unit, back: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    var filter by rememberSaveable(task.id) { mutableStateOf(RunFilter.ALL) }
    var searching by rememberSaveable(task.id) { mutableStateOf(false) }
    var query by rememberSaveable(task.id) { mutableStateOf(String()) }
    val rows = remember(task, filter, query, strings) { task.findRuns(filter, query, strings) }
    fun reset() {
        query = String()
        filter = RunFilter.ALL
        searching = false
        focus.clearFocus()
        list.requestScrollToItem(0)
    }
    ToolsPage(strings.get(R.string.task_center_history), { if (searching) reset() else back() }, actions = {
        ThetaIconButton(onClick = {
            if (searching) reset() else {
                searching = true
                list.requestScrollToItem(0)
            }
        }) {
            if (searching) Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.close), tint = colors.onSurface)
            else Icon(painterResource(R.drawable.ic_chat_search), strings.get(R.string.task_history_search), tint = colors.onSurface)
        }
    }) {
        if (searching) {
            ThetaTextField(query, { query = it; list.requestScrollToItem(0) },
                Modifier.fillMaxWidth().padding(horizontal = 14.dp).focusRequester(requester), singleLine = true,
                placeholder = { Text(strings.get(R.string.task_history_hint)) },
                trailingIcon = if (query.isEmpty()) null else ({
                    ThetaIconButton(onClick = { query = String(); list.requestScrollToItem(0) }) {
                        Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear), tint = colors.onSurfaceVariant)
                    }
                }))
            LaunchedEffect(requester) { if (query.isEmpty()) requester.requestFocus() }
        }
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(Modifier.padding(horizontal = 4.dp)) {
                    Text(task.name, color = colors.onSurface, style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RunFilter.entries.forEach { item ->
                            if (searching || item == RunFilter.ALL || item == RunFilter.REVIEW) {
                                ThetaFilterChip(filter == item, {
                                    filter = item
                                    list.requestScrollToItem(0)
                                    focus.clearFocus()
                                }, strings.get(item.title))
                            }
                        }
                    }
                }
            }
            if (filter == RunFilter.ALL && query.isBlank() && task.inProgress) item {
                SettingsCard {
                    Text(strings.get(task.shortStatus()), Modifier.padding(16.dp), color = colors.primary)
                    if (task.activeToken != null) task.sessionId?.let { id ->
                        SettingsLink(strings.get(R.string.automation_result), null) { open(id) }
                    }
                }
            }
            if (rows.isEmpty() && (filter != RunFilter.ALL || query.isNotBlank())) item {
                val empty = if (filter == RunFilter.REVIEW && query.isBlank()) R.string.task_center_no_review
                    else R.string.task_history_none
                SettingsEmptyStateCard(R.drawable.ic_chat_search, strings.get(empty), strings.get(R.string.task_history_hint),
                    strings.get(R.string.task_center_reset), onAction = ::reset)
            }
            items(rows) { run ->
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically) {
                            Text(strings.get(run.status.runLabel()), style = MaterialTheme.typography.titleMedium,
                                color = if (run.status.needsReview) colors.error else colors.onSurface)
                            Text(strings.get(when (run.trial) {
                                true -> R.string.task_center_trial
                                false -> R.string.task_center_scheduled
                                null -> R.string.task_center_legacy
                            }), color = colors.primary, style = MaterialTheme.typography.labelLarge)
                        }
                        val zone = run.zone ?: task.schedule.zone
                        val dispatch = run.dispatch
                        val time = dispatchTime(run.startedAt, zone)
                        if (dispatch == null) {
                            Text(time, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        } else {
                            Text(dispatch.description(run.startedAt, strings),
                                style = MaterialTheme.typography.labelLarge, color = colors.primary)
                            Text(strings.get(R.string.task_trigger_plan, dispatchTime(dispatch.plannedAt, zone)),
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            Text(strings.get(R.string.task_trigger_received, time),
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        val duration = run.finishedAt?.let { end ->
                            val seconds = (end - run.startedAt) / 1000
                            if (seconds < 1) strings.get(R.string.task_center_short_duration)
                            else strings.get(R.string.task_center_duration, seconds)
                        }
                        val model = run.requested?.label(strings) ?: run.modelId
                        val info = if (model != null && duration != null)
                            strings.get(R.string.task_center_run_info, model, duration) else model ?: duration
                        if (info != null) Text(info, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        if (run.toolScope.groups != null) Text(run.toolScope.historyLabel(strings),
                            style = MaterialTheme.typography.labelMedium, color = colors.primary)
                        run.report?.let { report ->
                            Text(strings.get(if (report.changed) R.string.task_notebook_changed else R.string.task_notebook_unchanged),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (report.changed) colors.primary else colors.onSurfaceVariant)
                            if (report.summary != run.preview) Text(taskPreview(report.summary),
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        if (run.preview.isNotBlank()) Text(taskPreview(run.preview), style = MaterialTheme.typography.bodyMedium)
                    }
                    run.sessionId?.let { id ->
                        SettingsCardDivider()
                        SettingsLink(strings.get(R.string.automation_result), null) { open(id) }
                    }
                }
            }
        }
    }
}
