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
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun TaskHistory(task: ScheduledTask, open: (String) -> Unit, back: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    var review by rememberSaveable(task.id) { mutableStateOf(false) }
    val rows = remember(task, review) { task.completedRuns().filter { !review || it.status.needsReview } }
    ToolsPage(strings.get(R.string.task_center_history), back, actions = {}) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(Modifier.padding(horizontal = 4.dp)) {
                    Text(task.name, color = colors.onSurface, style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThetaFilterChip(!review, { review = false }, strings.get(R.string.task_center_all))
                        ThetaFilterChip(review, { review = true }, strings.get(R.string.task_center_review))
                    }
                }
            }
            if (!review && task.inProgress) item {
                SettingsCard {
                    Text(strings.get(task.shortStatus()), Modifier.padding(16.dp), color = colors.primary)
                    if (task.activeToken != null) task.sessionId?.let { id ->
                        SettingsLink(strings.get(R.string.automation_result), null) { open(id) }
                    }
                }
            }
            if (review && rows.isEmpty()) item { SettingsHintText(strings.get(R.string.task_center_no_review)) }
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
                        Text(formattedInstant(run.startedAt, run.zone ?: task.schedule.zone),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        val duration = run.finishedAt?.let { end ->
                            val seconds = (end - run.startedAt) / 1000
                            if (seconds < 1) strings.get(R.string.task_center_short_duration)
                            else strings.get(R.string.task_center_duration, seconds)
                        }
                        val info = if (run.modelId != null && duration != null)
                            strings.get(R.string.task_center_run_info, run.modelId, duration) else run.modelId ?: duration
                        if (info != null) Text(info, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        run.report?.let { report ->
                            Text(strings.get(if (report.changed) R.string.task_notebook_changed else R.string.task_notebook_unchanged),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (report.changed) colors.primary else colors.onSurfaceVariant)
                            if (report.summary != run.preview) Text(report.summary,
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        if (run.preview.isNotBlank()) Text(run.preview, style = MaterialTheme.typography.bodyMedium)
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
