package io.github.bytejuno.thetacore.automation

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import io.github.bytejuno.thetacore.R

internal const val DEFAULT_CATCH_UP_MINUTES = 180
internal const val MIN_CATCH_UP_MINUTES = 5
internal const val MAX_CATCH_UP_MINUTES = 1440
internal const val QUIET_START = "23:00"
internal const val QUIET_END = "07:30"

internal enum class LatePolicy(val label: Int) {
    WINDOW(R.string.task_timing_window), SKIP(R.string.task_timing_skip), UNLIMITED(R.string.task_timing_always)
}

internal fun TaskSchedule.latePolicy() = when (catchUpMinutes) {
    null -> LatePolicy.UNLIMITED
    0 -> LatePolicy.SKIP
    else -> LatePolicy.WINDOW
}

internal data class QuietHours(val start: LocalTime, val end: LocalTime) {
    init {
        require(start != end && start.second == 0 && end.second == 0 && start.nano == 0 && end.nano == 0)
    }

    operator fun contains(time: LocalTime): Boolean =
        if (start < end) time >= start && time < end else time >= start || time < end
}

/** A null window preserves the previous unlimited catch-up for existing definitions. */
internal fun TaskSchedule.skipReason(planned: Long, actual: Long): ScheduledStatus? {
    if (kind != ScheduleKind.ONCE && quiet != null &&
        Instant.ofEpochMilli(actual).atZone(ZoneId.of(zone)).toLocalTime() in quiet) return ScheduledStatus.QUIET
    val limit = catchUpMinutes ?: return null
    // A two-minute tolerance absorbs ordinary WorkManager delivery jitter even in skip mode.
    return ScheduledStatus.MISSED.takeIf { actual - planned > maxOf(limit, 2) * 60_000L }
}
