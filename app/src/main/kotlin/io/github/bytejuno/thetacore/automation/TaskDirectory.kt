package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import java.time.Instant

internal enum class TaskPreset(val title: Int, val prompt: Int, val kind: ScheduleKind, val time: String) {
    MORNING(R.string.task_center_morning, R.string.task_center_morning_prompt, ScheduleKind.DAILY, "08:00"),
    WEEKLY(R.string.task_center_weekly, R.string.task_center_weekly_prompt, ScheduleKind.WEEKLY, "09:00"),
    EVENING(R.string.task_center_evening, R.string.task_center_evening_prompt, ScheduleKind.DAILY, "21:00"),
}

internal enum class TaskScope(val title: Int) {
    ALL(R.string.task_center_all), ACTIVE(R.string.task_center_active),
    PAUSED(R.string.task_center_paused), REVIEW(R.string.task_center_review);

    fun includes(task: ScheduledTask): Boolean = when (this) {
        ALL -> true
        ACTIVE -> task.enabled
        PAUSED -> !task.enabled
        REVIEW -> task.needsReview
    }
}

internal val ScheduledTask.needsReview get() = notebookNeedsReview || status.needsReview

internal val ScheduledStatus.needsReview get() = when (this) {
    ScheduledStatus.FAILED, ScheduledStatus.ATTENTION, ScheduledStatus.SAFE_MODE, ScheduledStatus.INTERRUPTED, ScheduledStatus.NO_MODEL -> true
    else -> false
}

internal val ScheduledTask.inProgress get() = activeToken != null || pendingTrial != null

internal val ScheduledTask.expired get() = !enabled && !inProgress && schedule.kind == ScheduleKind.ONCE && schedule.next(Instant.now()) == null

internal fun ScheduledStatus.runLabel() = when (this) {
    ScheduledStatus.FAILED -> R.string.task_center_failed
    ScheduledStatus.ATTENTION -> R.string.task_center_review
    ScheduledStatus.INTERRUPTED -> R.string.task_center_interrupted
    ScheduledStatus.SAFE_MODE -> R.string.task_center_safe_mode
    ScheduledStatus.BUSY -> R.string.task_center_skipped
    else -> scheduledStatusLabel(this)
}

internal fun ScheduledTask.shortStatus() = when {
    notebookNeedsReview -> R.string.task_center_review
    stopRequested -> R.string.task_stop_requested
    activeToken != null -> R.string.automation_running
    pendingTrial != null -> R.string.task_center_pending
    needsReview -> status.runLabel()
    status == ScheduledStatus.MISSED || status == ScheduledStatus.QUIET -> R.string.task_center_skipped
    status == ScheduledStatus.COMPLETE && schedule.kind == ScheduleKind.ONCE && !enabled -> R.string.automation_complete
    !enabled -> R.string.task_center_paused
    status == ScheduledStatus.BUSY -> R.string.task_center_skipped
    else -> scheduledStatusLabel(status)
}

internal fun TaskSchedule.label(strings: UiStrings): String {
    val day = when (kind) {
        ScheduleKind.ONCE -> requireNotNull(date)
        ScheduleKind.DAILY -> strings.get(R.string.automation_daily)
        ScheduleKind.WEEKLY -> weekdays.sorted().joinToString(", ") { strings.get(automationWeekdays[it - 1]) }
        ScheduleKind.INTERVAL -> return strings.get(R.string.task_center_interval_label, intervalMinutes, zone)
        ScheduleKind.CRON -> return strings.get(R.string.task_center_schedule, strings.get(R.string.task_center_cron), cron, zone)
    }
    return strings.get(R.string.task_center_schedule, day, time, zone)
}

internal fun List<ScheduledTask>.directory(scope: TaskScope, query: String): List<ScheduledTask> {
    val terms = query.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
    return filter { task ->
        scope.includes(task) && terms.all { term ->
            task.name.contains(term, true) || (!task.followDefault && task.model.modelId.contains(term, true)) ||
                task.activeModel?.matches(term) == true || task.runs.any { it.requested?.matches(term) == true } ||
                task.prompt.contains(term, true) || task.summary.contains(term, true) ||
                task.notebook.note.contains(term, true) || task.notebook.result.contains(term, true) ||
                task.schedule.zone.contains(term, true) || when (task.schedule.kind) {
                    ScheduleKind.CRON -> task.schedule.cron.contains(term, true)
                    ScheduleKind.INTERVAL -> task.schedule.intervalMinutes.toString().contains(term)
                    else -> task.schedule.time.contains(term, true)
                }
        }
    }.sortedWith(compareBy<ScheduledTask> {
        when {
            it.inProgress -> 0
            it.needsReview -> 1
            it.enabled -> 2
            else -> 3
        }
    }.thenBy { if (it.enabled) it.nextAt ?: Long.MAX_VALUE else Long.MAX_VALUE }
        .thenBy { it.name }.thenBy { it.id })
}
