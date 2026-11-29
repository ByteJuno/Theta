package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.provider.ModelRef
import java.time.*
import java.util.UUID

internal enum class ScheduleKind { ONCE, DAILY, WEEKLY }
internal enum class ScheduledStatus { READY, RUNNING, COMPLETE, ATTENTION, FAILED, SAFE_MODE, BUSY, INTERRUPTED }

/** A named zone is part of the definition, so travel cannot silently change a task's time. */
internal data class TaskSchedule(
    val kind: ScheduleKind,
    val zone: String,
    val time: String,
    val date: String? = null,
    val weekday: Int = 1,
) {
    init {
        ZoneId.of(zone); LocalTime.parse(time)
        require(weekday in 1..7)
        if (kind == ScheduleKind.ONCE) LocalDate.parse(requireNotNull(date))
    }
    fun next(after: Instant): Instant? {
        val zoneId = ZoneId.of(zone)
        val localTime = LocalTime.parse(time)
        if (kind == ScheduleKind.ONCE) return LocalDate.parse(date).atTime(localTime).atZone(zoneId).toInstant()
            .takeIf { it > after }
        val today = after.atZone(zoneId).toLocalDate()
        // atZone advances DST gaps and chooses the first offset in an overlap: once per date.
        return (0..7).asSequence().map { today.plusDays(it.toLong()) }
            .filter { kind != ScheduleKind.WEEKLY || it.dayOfWeek.value == weekday }
            .map { it.atTime(localTime).atZone(zoneId).toInstant() }.first { it > after }
    }
}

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
) {
    init {
        UUID.fromString(id); UUID.fromString(revision)
        require(name.isNotBlank() && name.length <= 120)
        require(prompt.isNotBlank() && prompt.length <= 32_000)
        require(model.providerId.isNotBlank() && model.providerId.length <= 128)
        require(model.modelId.isNotBlank() && model.modelId.length <= 256)
        require(personaId == null || personaId.length <= 512)
        require(summary.length <= 2000)
    }
}

internal data class TaskBook(val tasks: List<ScheduledTask> = emptyList(), val recovered: Boolean = false)
internal data class ScheduledOutcome(val status: ScheduledStatus, val summary: String = "")
