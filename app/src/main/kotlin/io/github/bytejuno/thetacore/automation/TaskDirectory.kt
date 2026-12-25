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

internal val ScheduledTask.inProgress get() = activeToken != null || pendingTrial != null || pendingEventToken != null

internal val ScheduledTask.expired get() = !isEventDriven && !enabled && !inProgress && schedule.kind == ScheduleKind.ONCE && schedule.next(Instant.now()) == null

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
    pendingTrial != null || pendingEventToken != null -> R.string.task_center_pending
    needsReview -> status.runLabel()
    status == ScheduledStatus.MISSED || status == ScheduledStatus.QUIET -> R.string.task_center_skipped
    isEventDriven && triggerCapReached && !enabled -> R.string.task_event_cap_reached
    status == ScheduledStatus.COMPLETE && !isEventDriven && schedule.kind == ScheduleKind.ONCE && !enabled -> R.string.automation_complete
    !enabled -> R.string.task_center_paused
    isEventDriven && status == ScheduledStatus.READY -> R.string.task_event_listening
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

internal fun EventTriggerKind.titleRes(): Int = when (this) {
    EventTriggerKind.CHARGING -> R.string.task_event_kind_charging
    EventTriggerKind.BATTERY_LEVEL -> R.string.task_event_kind_battery
    EventTriggerKind.NETWORK -> R.string.task_event_kind_network
    EventTriggerKind.BLUETOOTH -> R.string.task_event_kind_bluetooth
    EventTriggerKind.NOTIFICATION -> R.string.task_event_kind_notification
    EventTriggerKind.FOREGROUND_APP -> R.string.task_event_kind_foreground_app
    EventTriggerKind.SHARED_CONTENT -> R.string.task_event_kind_shared_content
}

internal fun TriggerEdge.titleRes(kind: EventTriggerKind): Int = when (kind) {
    EventTriggerKind.CHARGING -> if (this == TriggerEdge.CONNECTED) R.string.task_event_edge_charging_on else R.string.task_event_edge_charging_off
    EventTriggerKind.BATTERY_LEVEL -> if (this == TriggerEdge.AT_OR_BELOW) R.string.task_event_edge_battery_below else R.string.task_event_edge_battery_above
    EventTriggerKind.NETWORK -> if (this == TriggerEdge.CONNECTED) R.string.task_event_edge_network_on else R.string.task_event_edge_network_off
    EventTriggerKind.BLUETOOTH -> if (this == TriggerEdge.CONNECTED) R.string.task_event_edge_bluetooth_on else R.string.task_event_edge_bluetooth_off
    EventTriggerKind.NOTIFICATION, EventTriggerKind.FOREGROUND_APP, EventTriggerKind.SHARED_CONTENT -> R.string.task_event_edge_network_on
}

internal fun NetworkTransportFilter.titleRes(): Int = when (this) {
    NetworkTransportFilter.ANY -> R.string.task_event_network_any
    NetworkTransportFilter.WIFI -> R.string.task_event_network_wifi
    NetworkTransportFilter.CELLULAR -> R.string.task_event_network_cellular
}

internal fun TaskEventTrigger.label(strings: UiStrings, includeCooldown: Boolean = false): String {
    val base = when (kind) {
        EventTriggerKind.CHARGING -> strings.get(
            if (edge == TriggerEdge.CONNECTED) R.string.task_event_summary_charging_on
            else R.string.task_event_summary_charging_off,
        )
        EventTriggerKind.BATTERY_LEVEL -> strings.get(
            if (edge == TriggerEdge.AT_OR_BELOW) R.string.task_event_summary_battery_below
            else R.string.task_event_summary_battery_above,
            batteryPercent,
        )
        EventTriggerKind.NETWORK -> {
            val net = strings.get(networkTransport.titleRes())
            strings.get(
                if (edge == TriggerEdge.CONNECTED) R.string.task_event_summary_network_on
                else R.string.task_event_summary_network_off,
                net,
            )
        }
        EventTriggerKind.BLUETOOTH -> {
            val device = textContains.trim()
            if (device.isEmpty()) {
                strings.get(
                    if (edge == TriggerEdge.CONNECTED) R.string.task_event_summary_bluetooth_on
                    else R.string.task_event_summary_bluetooth_off,
                )
            } else {
                strings.get(
                    if (edge == TriggerEdge.CONNECTED) R.string.task_event_summary_bluetooth_on_filter
                    else R.string.task_event_summary_bluetooth_off_filter,
                    device,
                )
            }
        }
        EventTriggerKind.NOTIFICATION -> {
            val filter = listOf(packageFilter.trim(), textContains.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
            if (filter.isEmpty()) strings.get(R.string.task_event_summary_notification_any)
            else strings.get(R.string.task_event_summary_notification_filtered, filter)
        }
        EventTriggerKind.FOREGROUND_APP -> strings.get(R.string.task_event_summary_foreground_app, packageFilter.trim())
        EventTriggerKind.SHARED_CONTENT -> {
            val filter = listOf(packageFilter.trim(), textContains.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
            if (filter.isEmpty()) strings.get(R.string.task_event_summary_shared_content_any)
            else strings.get(R.string.task_event_summary_shared_content_filtered, filter)
        }
    }
    return if (includeCooldown && cooldownMinutes > 0) {
        strings.get(R.string.task_event_summary_with_cooldown, base, cooldownMinutes)
    } else base
}

internal fun ScheduledTask.scheduleOrTriggerLabel(strings: UiStrings): String =
    trigger?.label(strings) ?: schedule.label(strings)

internal fun List<ScheduledTask>.directory(scope: TaskScope, query: String): List<ScheduledTask> {
    val terms = query.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
    return filter { task ->
        scope.includes(task) && terms.all { term ->
            task.name.contains(term, true) || (!task.followDefault && task.model.modelId.contains(term, true)) ||
                task.activeModel?.matches(term) == true || task.runs.any { it.requested?.matches(term) == true } ||
                task.prompt.contains(term, true) || task.summary.contains(term, true) ||
                task.notebook.note.contains(term, true) || task.notebook.result.contains(term, true) ||
                task.trigger?.let { t ->
                    t.kind.name.contains(term, true) || t.packageFilter.contains(term, true) ||
                        t.textContains.contains(term, true)
                } == true ||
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
