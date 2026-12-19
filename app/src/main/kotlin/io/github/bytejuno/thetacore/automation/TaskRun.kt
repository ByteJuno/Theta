package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import java.time.Duration
import java.time.Instant

/** Result metadata only. No occurrence token or worker input is retained in the timeline. */
internal const val TASK_RUN_LIMIT = 50

/** The worker that claimed an occurrence, independent of the current permission or task settings. */
internal data class TaskDispatch(val plannedAt: Long, val viaAlarm: Boolean) {
    val label get() = if (viaAlarm) R.string.task_trigger_alarm else R.string.task_trigger_work

    fun description(startedAt: Long, strings: UiStrings): String {
        val source = strings.get(label)
        val seconds = Duration.between(Instant.ofEpochMilli(plannedAt), Instant.ofEpochMilli(startedAt)).seconds
        val delay = when {
            seconds < 0 -> return source
            seconds == 0L -> strings.get(R.string.task_trigger_prompt)
            seconds < 60 -> strings.get(R.string.task_trigger_seconds, seconds)
            else -> strings.get(R.string.task_trigger_minutes, seconds / 60, seconds % 60)
        }
        return strings.get(R.string.task_center_run_info, source, delay)
    }
}

internal data class TaskRun(
    val startedAt: Long,
    val finishedAt: Long?,
    val trial: Boolean?,
    val status: ScheduledStatus,
    val sessionId: String?,
    val modelId: String?,
    val zone: String?,
    val preview: String,
    val report: TaskReport? = null,
    val dispatch: TaskDispatch? = null,
) {
    init {
        require(status != ScheduledStatus.READY && status != ScheduledStatus.RUNNING)
        require(finishedAt == null || finishedAt >= startedAt)
        require(sessionId == null || sessionId.length <= 512)
        require(modelId == null || modelId.length <= 256)
        require(preview.length <= 180)
        require(report == null || (trial == false && status == ScheduledStatus.COMPLETE &&
            report.summary.isNotBlank() && report.summary.length <= 300))
        if (zone != null) java.time.ZoneId.of(zone)
    }
}

private fun ScheduledTask.snapshotRun(finishedAt: Long?, legacy: Boolean = false): TaskRun? {
    val start = lastAt ?: return null
    if (status == ScheduledStatus.RUNNING || status == ScheduledStatus.READY) return null
    val text = summary.trim().take(180).dropLastWhile { it.isHighSurrogate() }
    return TaskRun(start, finishedAt?.takeIf { it >= start }, lastToken?.startsWith("trial-"), status,
        sessionId?.takeIf { it.length <= 512 }, model.modelId.takeUnless { legacy },
        schedule.zone.takeUnless { legacy }, text, dispatch = activeDispatch.takeUnless { legacy })
}

/** Version 1 books know the last result but may have changed model or zone since it ran. */
internal fun ScheduledTask.completedRuns(): List<TaskRun> = runs.ifEmpty {
    listOfNotNull(snapshotRun(null, legacy = true))
}

internal fun ScheduledTask.recordResult(finishedAt: Long?, report: TaskReport? = null): ScheduledTask {
    val result = snapshotRun(finishedAt) ?: return this
    return copy(activeDispatch = null, runs = listOf(result.copy(report = report)) + runs.take(TASK_RUN_LIMIT - 1))
}

internal enum class RunFilter(val title: Int) {
    ALL(R.string.task_center_all), REVIEW(R.string.task_center_review),
    ALARM(R.string.task_trigger_alarm), BACKGROUND(R.string.task_trigger_work), TRIAL(R.string.task_center_trial);

    fun accepts(row: TaskRun): Boolean = when (this) {
        ALL -> true
        REVIEW -> row.status.needsReview
        ALARM -> row.dispatch?.viaAlarm == true
        BACKGROUND -> row.dispatch?.viaAlarm == false
        TRIAL -> row.trial == true
    }
}

internal fun ScheduledTask.findRuns(filter: RunFilter, query: String, strings: UiStrings): List<TaskRun> {
    val words = query.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
    return completedRuns().filter { row ->
        if (!filter.accepts(row)) return@filter false
        if (words.isEmpty()) return@filter true
        val zone = row.zone ?: schedule.zone
        val fields = listOfNotNull(row.modelId, row.preview, row.report?.summary, strings.get(row.status.runLabel()),
            dispatchTime(row.startedAt, zone), row.dispatch?.let { dispatchTime(it.plannedAt, zone) },
            row.dispatch?.let { strings.get(it.label) }, strings.get(when (row.trial) {
                true -> R.string.task_center_trial
                false -> R.string.task_center_scheduled
                null -> R.string.task_center_legacy
            }))
        words.all { word -> fields.any { it.contains(word, ignoreCase = true) } }
    }
}
