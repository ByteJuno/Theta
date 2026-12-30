package io.github.bytejuno.thetacore.automation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.TaskTimelineEntry
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Search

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
        SettingsHeaderIconAction(
            symbol = if (searching) MiuixIcons.Symbol.Close1 else MiuixIcons.Symbol.Search,
            fallbackDrawable = if (searching) R.drawable.ic_chat_remove_image else R.drawable.ic_chat_search,
            description = strings.get(if (searching) R.string.close else R.string.task_history_search),
        ) {
            if (searching) reset() else {
                searching = true
                list.requestScrollToItem(0)
            }
        }
    }) {
        val sidePadding = settingsContentInset()
        if (searching) {
            ThetaSearchField(
                query = query,
                onQueryChange = { query = it; list.requestScrollToItem(0) },
                placeholder = strings.get(R.string.task_history_hint),
                modifier = Modifier.fillMaxWidth().padding(horizontal = sidePadding).focusRequester(requester),
                onClear = { query = String(); list.requestScrollToItem(0) },
            )
            LaunchedEffect(requester) { if (query.isEmpty()) requester.requestFocus() }
        }
        LazyColumn(Modifier.fillMaxSize(), state = list,
            contentPadding = PaddingValues(start = sidePadding, end = sidePadding, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.Top) {
            item {
                Column(Modifier.padding(horizontal = 4.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(task.name, color = colors.onSurface, style = MaterialTheme.typography.titleMedium)
                    val scopes = if (searching) RunFilter.entries else listOf(RunFilter.ALL, RunFilter.REVIEW)
                    SettingsFilterBar(scopes, filter, { strings.get(it.title) }) { item ->
                        filter = item
                        list.requestScrollToItem(0)
                        focus.clearFocus()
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
            itemsIndexed(rows) { index, run ->
                val marker = if (run.status.needsReview) colors.error else colors.primary
                TaskTimelineEntry(index == 0, index == rows.lastIndex, marker) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                            itemVerticalAlignment = Alignment.CenterVertically) {
                            Text(strings.get(run.status.runLabel()), style = MaterialTheme.typography.titleSmall,
                                color = if (run.status.needsReview) colors.error else colors.onSurface)
                            Text(strings.get(when (run.trial) {
                                true -> R.string.task_center_trial
                                false -> if (task.isEventDriven) R.string.task_event_run_tag else R.string.task_center_scheduled
                                null -> R.string.task_center_legacy
                            }), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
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
                        if (run.preview.isNotBlank()) Text(taskPreview(run.preview), style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurface)
                    }
                    run.sessionId?.let { id ->
                        ThetaTextButton({ open(id) }, contentPadding = PaddingValues(0.dp)) {
                            Text(strings.get(R.string.automation_result))
                        }
                    }
                }
            }
        }
    }
}
