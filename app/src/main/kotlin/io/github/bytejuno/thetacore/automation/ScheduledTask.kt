package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.QuickModelChoice
import java.time.*
import java.util.UUID

internal enum class ScheduleKind { ONCE, DAILY, WEEKLY, INTERVAL, CRON }
internal enum class ScheduledStatus { READY, RUNNING, COMPLETE, ATTENTION, FAILED, SAFE_MODE, BUSY, INTERRUPTED, QUIET, MISSED, STOPPED, NO_MODEL }

/** A named zone is part of the definition, so travel cannot silently change a task's time. */
internal data class TaskSchedule(
    val kind: ScheduleKind,
    val zone: String,
    val time: String,
    val date: String? = null,
    val weekday: Int = 1,
    val weekdays: Set<Int> = setOf(weekday),
    val intervalMinutes: Int = 60,
    val cron: String = WEEKDAY_CRON,
    val quiet: QuietHours? = null,
    val catchUpMinutes: Int? = null,
    val exactWakeup: Boolean = false,
) {
    private val calendar = if (kind == ScheduleKind.CRON) CronSchedule(cron, quiet) else null
    init {
        ZoneId.of(zone); LocalTime.parse(time)
        require(weekday in weekdays && weekdays.all { it in 1..7 })
        require(intervalMinutes in MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES)
        require(cron.length <= MAX_CRON_LENGTH)
        require(catchUpMinutes == null || catchUpMinutes == 0 || catchUpMinutes in MIN_CATCH_UP_MINUTES..MAX_CATCH_UP_MINUTES)
        require(kind != ScheduleKind.ONCE || quiet == null)
        if (kind == ScheduleKind.ONCE) LocalDate.parse(requireNotNull(date))
    }
    fun next(after: Instant): Instant? {
        val zoneId = ZoneId.of(zone)
        if (calendar != null) return calendar.next(after, zoneId)
        if (kind == ScheduleKind.INTERVAL) {
            // Keep the interval grid. At most 1440 distinct local minutes exist in a day.
            var candidate = after
            repeat(1440) {
                candidate = candidate.plusSeconds(60L * intervalMinutes)
                if (quiet == null || candidate.atZone(zoneId).toLocalTime() !in quiet) return candidate
            }
            return null
        }
        val localTime = LocalTime.parse(time)
        if (kind == ScheduleKind.ONCE) return LocalDate.parse(date).atTime(localTime).atZone(zoneId).toInstant()
            .takeIf { it > after }
        val today = after.atZone(zoneId).toLocalDate()
        if (quiet != null && localTime in quiet) return null
        // atZone advances DST gaps and chooses the first offset in an overlap: once per date.
        return (0..14).asSequence().map { today.plusDays(it.toLong()) }
            .filter { kind != ScheduleKind.WEEKLY || it.dayOfWeek.value in weekdays }
            .map { it.atTime(localTime).atZone(zoneId) }
            .filter { quiet == null || it.toLocalTime() !in quiet }.map { it.toInstant() }.firstOrNull { it > after }
    }
}

internal const val DEFAULT_TASK_RETENTION = 20
internal const val MIN_TASK_RETENTION = 1
internal const val MAX_TASK_RETENTION = 500
internal val TASK_RETENTION_CHOICES = listOf(10, 20, 50, 100, 0)

internal data class ScheduledTask(
    val id: String = UUID.randomUUID().toString(),
    val revision: String = UUID.randomUUID().toString(),
    val name: String,
    val prompt: String,
    val schedule: TaskSchedule,
    val model: ModelRef,
    val personaId: String? = null,
    val enabled: Boolean = true,
    val nextAt: Long? = null,
    val lastAt: Long? = null,
    val status: ScheduledStatus = ScheduledStatus.READY,
    val summary: String = "",
    val sessionId: String? = null,
    val activeToken: String? = null,
    val lastToken: String? = null,
    val pendingTrial: String? = null,
    val runs: List<TaskRun> = emptyList(),
    val delivery: TaskDelivery = TaskDelivery.ALWAYS,
    val notebook: TaskNotebook = TaskNotebook(),
    val notebookNeedsReview: Boolean = false,
    val activeDispatch: TaskDispatch? = null,
    val stopRequested: Boolean = false,
    val followDefault: Boolean = false,
    val reasoning: String? = QuickModelChoice.CONFIGURED,
    val activeModel: TaskRunModel? = null,
    val toolScope: TaskToolScope = TaskToolScope(),
    val channel: Boolean = false,
    val groupId: String? = null,
    val reuseSession: Boolean = false,
    val persistentSessionId: String? = null,
    val retentionLimit: Int = DEFAULT_TASK_RETENTION,
    val skipUnchangedArchive: Boolean = true,
    val trigger: TaskEventTrigger? = null,
    val triggerCount: Int = 0,
    val lastTriggeredAt: Long? = null,
    val pendingEventToken: String? = null,
    val pendingEventContext: String? = null,
) {
    val modelChoice get() = QuickModelChoice(model.takeUnless { followDefault }, reasoning)
    val isEventDriven get() = trigger != null
    val triggerCapReached get() = trigger?.maxTriggers?.let { triggerCount >= it } == true

    /** Guardrail: discard redundant unpromoted archive sessions when a watchdog detects no change. */
    fun shouldDiscardUnchangedArchive(
        previous: ScheduledOutcome?,
        report: TaskReport?,
        trial: Boolean,
    ): Boolean {
        if (trial || reuseSession || !skipUnchangedArchive || status != ScheduledStatus.COMPLETE) return false
        return when (delivery) {
            TaskDelivery.IMPORTANT -> report != null && !report.changed
            TaskDelivery.CHANGED -> previous != null &&
                previous.status == ScheduledStatus.COMPLETE &&
                previous.summary.trim() == summary.trim()
            else -> false
        }
    }

    // A backup cannot transfer the live owner of a run to another process or device.
    fun withoutRunOwner() = if (status != ScheduledStatus.RUNNING && activeToken == null) this else
        copy(status = ScheduledStatus.INTERRUPTED, enabled = false, nextAt = null, pendingTrial = null,
            pendingEventToken = null, pendingEventContext = null, activeToken = null,
            activeDispatch = null, activeModel = null, stopRequested = false)

    init {
        require(reasoning == QuickModelChoice.CONFIGURED || reasoning == null || reasoning.matches(Regex("[A-Za-z0-9_-]{1,64}")))
        UUID.fromString(id); UUID.fromString(revision)
        require(name.isNotBlank() && name.length <= 120)
        require(prompt.isNotBlank() && prompt.length <= 32_000)
        require(model.providerId.isNotBlank() && model.providerId.length <= 128)
        require(model.modelId.isNotBlank() && model.modelId.length <= 256)
        require(personaId == null || personaId.length <= 512)
        require(summary.length <= 2000)
        require(runs.size <= TASK_RUN_LIMIT)
        require(groupId == null || (groupId.isNotBlank() && groupId.length <= 64))
        require(persistentSessionId == null || (persistentSessionId.isNotBlank() && persistentSessionId.length <= 512))
        require(retentionLimit == 0 || retentionLimit in MIN_TASK_RETENTION..MAX_TASK_RETENTION)
        require(triggerCount >= 0)
        require(pendingEventContext == null || pendingEventContext.length <= MAX_EVENT_CONTEXT_CHARS)
    }
}

internal data class TaskBook(val tasks: List<ScheduledTask> = emptyList(), val recovered: Boolean = false)
internal data class ScheduledOutcome(val status: ScheduledStatus, val summary: String = "",
    val progress: String? = null, val report: TaskReport? = null, val cleanInterruption: Boolean = false)

internal fun ScheduledTask.runTools(token: String): Set<String> = buildSet {
    if (token.startsWith(revision + ":")) {
        if (notebook.carryResult) add(TASK_PROGRESS_KEY)
        if (delivery == TaskDelivery.IMPORTANT) add(TASK_REPORT_KEY)
    }
}
