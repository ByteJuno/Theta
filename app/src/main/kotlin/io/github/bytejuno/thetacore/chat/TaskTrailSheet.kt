package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.automation.TimelineDayHeader
import io.github.bytejuno.thetacore.automation.timelineClockLabel
import io.github.bytejuno.thetacore.ui.theme.TaskTimelineEntry
import io.github.bytejuno.thetacore.ui.theme.tabularNums
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import java.time.Instant
import java.time.ZoneId

@Composable
internal fun TaskTrailRows(trail: List<TaskCheckpoint>, showTitle: Boolean = true) {
    if (trail.isEmpty()) return
    val strings = uiStrings()
    val zone = remember { ZoneId.systemDefault() }
    val colors = MaterialTheme.colorScheme
    if (showTitle) Text(strings.get(R.string.task_history_title), style = MaterialTheme.typography.titleMedium)
    val groups = remember(trail) { trail.asReversed().groupBy { it.group }.values.map { it.asReversed() } }
    Column(Modifier.fillMaxWidth()) {
        for (rows in groups) {
            val original = rows.first()
            Text(original.label, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleMedium)
            val days = remember(rows, zone) { rows.map { Instant.ofEpochMilli(it.time).atZone(zone).toLocalDate() } }
            rows.forEachIndexed { index, point ->
                val first = days.getOrNull(index - 1) != days[index]
                if (first) TimelineDayHeader(point.time, zone)
                val marker = when (point.phase) {
                    WakeupTaskPhase.FAILED, WakeupTaskPhase.INTERRUPTED, WakeupTaskPhase.TIMED_OUT -> colors.error
                    WakeupTaskPhase.CANCELLED -> colors.onSurfaceVariant
                    else -> if (index == rows.lastIndex) colors.primary else colors.onSurfaceVariant
                }
                TaskTimelineEntry(first, days.getOrNull(index + 1) != days[index], marker) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        Text(timelineClockLabel(point.time, zone), style = MaterialTheme.typography.titleSmall.tabularNums())
                        Text(strings.get(when (point.phase) {
                            WakeupTaskPhase.WAITING -> R.string.task_waiting
                            WakeupTaskPhase.READY -> R.string.task_ready
                            WakeupTaskPhase.CONTINUING -> R.string.task_continuing
                            WakeupTaskPhase.FINISHED -> R.string.task_finished
                            WakeupTaskPhase.INTERRUPTED -> R.string.task_interrupted
                            WakeupTaskPhase.CANCELLED -> R.string.task_cancelled
                            WakeupTaskPhase.TIMED_OUT -> R.string.task_timed_out
                            WakeupTaskPhase.HELD -> R.string.task_held
                            WakeupTaskPhase.RESUMED -> R.string.task_resumed
                            WakeupTaskPhase.FAILED -> R.string.task_failed
                        }), style = MaterialTheme.typography.bodyMedium, color = marker)
                    }
                    val previous = rows.getOrNull(index - 1)
                    if (point.watch != original.watch && (first || previous?.watch != point.watch || previous.label != point.label)) {
                        Text(point.label, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
