package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.calendar.Appointment
import io.github.bytejuno.thetacore.calendar.displayInstant
import io.github.bytejuno.thetacore.notification.RecentNotification
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal data class BriefWindow(val start: Long, val end: Long) {
    init { require(end > start) }
    fun overlaps(other: BriefWindow) = start < other.end && other.start < end
    fun utc() = Instant.ofEpochMilli(start).toString() + "/" + Instant.ofEpochMilli(end)
}

internal fun Set<BriefSource>.canCompareTimes() =
    BriefSource.CALENDAR in this && BriefSource.NOTIFICATION in this

internal fun BriefPolicy.calendarSignal(event: Appointment, zone: ZoneId): BriefSignal {
    val window = if (compareTimes && sources.canCompareTimes() && !event.allDay && event.end > event.start)
        BriefWindow(event.start, event.end) else null
    return BriefSignal(BriefSource.CALENDAR, displayInstant(event.start, event.allDay, zone), event.title, window = window)
}

internal fun BriefPolicy.notificationSignal(item: RecentNotification, zone: ZoneId): BriefSignal {
    val label = item.appName + " · " + item.title
    val window = if (compareTimes && sources.canCompareTimes() && label.length <= 280)
        titleWindow(item.title, item.postedAtEpochMs, zone) else null
    return BriefSignal(BriefSource.NOTIFICATION, item.postedAtEpochMs, label, window = window)
}

private val datedRange = Regex(
    """(?<![\da-z])(\d{4}-\d{2}-\d{2}|今天|今日|明天|明日|today|tomorrow)\s*(?:at\s+)?""" +
        """([01]?\d|2[0-3])[:：]([0-5]\d)\s*[-–—~～至到]\s*([01]?\d|2[0-3])[:：]([0-5]\d)(?![\d:：a-z])""",
    RegexOption.IGNORE_CASE,
)
private val clockTime = Regex("""\d{1,2}[:：]\d{2}""")
private val ambiguous = Regex(
    """\b(?:[ap]\.?m\.?|[ECMP][SD]T|UTC|GMT|JST|CET|BST)\b|时区|時區|北京时间|台北時間|取消|已结束|已結束|cancel|\d{2}:\d{2}\s*[+-]\d{4}\b""",
    RegexOption.IGNORE_CASE,
)

// Only a single, explicitly dated, same-day local range. The post time is never the appointment time.
internal fun titleWindow(title: String, posted: Long, zone: ZoneId): BriefWindow? {
    if (title.length > 280 || ambiguous.containsMatchIn(title) || clockTime.findAll(title).count() != 2) return null
    val match = datedRange.find(title) ?: return null
    // Do not silently interpret extra time or zone suffixes as device-local.
    if (title.substring(match.range.last + 1).trimStart().firstOrNull() in listOf('+', '-', '−', '～', '至', '到')) return null
    val (day, h1, m1, h2, m2) = match.destructured
    return try {
        val postedDay = Instant.ofEpochMilli(posted).atZone(zone).toLocalDate()
        val date = when (day.lowercase(Locale.ROOT)) {
            "今天", "今日", "today" -> postedDay
            "明天", "明日", "tomorrow" -> postedDay.plusDays(1)
            else -> LocalDate.parse(day)
        }
        fun millis(hour: String, minute: String): Long? {
            val local = date.atTime(hour.toInt(), minute.toInt())
            val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
            return local.toInstant(offset).toEpochMilli()
        }
        val start = millis(h1, m1) ?: return null
        val end = millis(h2, m2) ?: return null
        if (end > start) BriefWindow(start, end) else null
    } catch (_: DateTimeException) { null }
}

internal fun List<BriefSignal>.timeMatch(now: Long, fresh: Set<BriefSignal>): List<BriefSignal> {
    val notices = filter { it.source == BriefSource.NOTIFICATION && it.window != null }
    for (event in this) {
        if (event.source != BriefSource.CALENDAR || event.window == null || event.time != event.window.start) continue
        val notice = notices.firstOrNull {
            val window = requireNotNull(it.window)
            (event in fresh || it in fresh) && window.start >= now && window.start - now <= 86_400_000L &&
                window.overlaps(event.window)
        }
        if (notice != null) return listOf(event, notice)
    }
    return emptyList()
}
