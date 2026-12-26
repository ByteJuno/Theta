package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import io.github.bytejuno.thetacore.uiStrings
import java.text.DateFormat
import java.util.Date

@Composable
internal fun TaskTrailSheet(trail: List<TaskCheckpoint>, close: () -> Unit) {
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
            TaskTrailRows(trail)
        }
    }
}

@Composable
internal fun TaskTrailRows(trail: List<TaskCheckpoint>) {
    if (trail.isEmpty()) return
    val strings = uiStrings()
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Text(strings.get(R.string.task_history_title), style = MaterialTheme.typography.titleMedium)
    val groups = remember(trail) { trail.asReversed().groupBy { it.group }.values.toList() }
    groups.forEach { rows ->
        Text(rows.last().label, Modifier.padding(top = 14.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge)
        rows.asReversed().forEach { point ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(format.format(Date(point.time)), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    if (point.watch != rows.last().watch) Text(point.label, style = MaterialTheme.typography.labelMedium)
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
                    }), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
