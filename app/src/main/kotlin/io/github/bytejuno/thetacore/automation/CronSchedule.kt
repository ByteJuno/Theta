package io.github.bytejuno.thetacore.automation

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal const val WEEKDAY_CRON = "0 9 * * 1-5"
internal const val MAX_CRON_LENGTH = 160
internal const val MIN_INTERVAL_MINUTES = 5
internal const val MAX_INTERVAL_MINUTES = 7 * 24 * 60

/** Numeric five-field cron. Search matching calendar dates, never each elapsed minute. */
internal class CronSchedule(expression: String, quiet: QuietHours? = null) {
    private val fields = expression.also { require(it.length <= MAX_CRON_LENGTH) }
        .trim().split(Regex("""\s+""")).also { require(it.size == 5) }
    private val minutes = values(fields[0], 0..59)
    private val hours = values(fields[1], 0..23)
    private val dates = values(fields[2], 1..31)
    private val months = values(fields[3], 1..12)
    private val weekdays = values(fields[4], 0..7).map { it % 7 }.toSet()
    private val allowed = hours.associateWith { hour ->
        minutes.filter { quiet == null || java.time.LocalTime.of(hour, it) !in quiet }
    }.filterValues { it.isNotEmpty() }

    private fun values(text: String, range: IntRange): Set<Int> {
        fun number(raw: String, allowed: IntRange): Int {
            require(raw.isNotEmpty() && raw.all { it in '0'..'9' })
            return raw.toInt().also { require(it in allowed) }
        }
        val result = sortedSetOf<Int>()
        for (part in text.split(',')) {
            val base = part.substringBefore('/')
            val step = if ('/' in part) number(part.substringAfter('/'), 1..range.count()) else 1
            val span = when {
                base == "*" -> range
                '-' in base -> number(base.substringBefore('-'), range)..number(base.substringAfter('-'), range)
                else -> number(base, range).let { it..if ('/' in part) range.last else it }
            }
            require(!span.isEmpty())
            result.addAll(span step step)
        }
        return result
    }

    private fun matches(date: LocalDate): Boolean {
        if (date.monthValue !in months) return false
        val byDate = date.dayOfMonth in dates
        val byWeek = date.dayOfWeek.value % 7 in weekdays
        return if (fields[2].startsWith('*') || fields[4].startsWith('*')) byDate && byWeek else byDate || byWeek
    }

    fun next(after: Instant, zone: ZoneId): Instant? {
        if (allowed.isEmpty()) return null
        val local = after.atZone(zone)
        val start = local.toLocalDate()
        // Eight years covers the leap-day gap across a non-leap century such as 2100.
        val last = start.plusYears(8)
        var day = start
        while (!day.isAfter(last)) {
            if (matches(day)) for ((hour, available) in allowed) {
                if (day == start && hour < local.hour) continue
                for (minute in available) {
                    if (day == start && hour == local.hour && minute <= local.minute) continue
                    val wall = day.atTime(hour, minute)
                    // Skip gaps and choose the first offset of a repeated wall-clock minute.
                    val offset = zone.rules.getValidOffsets(wall).firstOrNull() ?: continue
                    val candidate = wall.toInstant(offset)
                    if (candidate > after) return candidate
                }
            }
            day = day.plusDays(1)
        }
        return null
    }
}
