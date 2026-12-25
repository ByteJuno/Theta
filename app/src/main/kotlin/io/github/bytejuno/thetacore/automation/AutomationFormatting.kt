package io.github.bytejuno.thetacore.automation

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val minuteStamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm VV")
private val secondStamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss VV")

internal fun formattedInstant(millis: Long, zone: String): String = Instant.ofEpochMilli(millis).atZone(ZoneId.of(zone))
    .format(minuteStamp)

internal fun dispatchTime(millis: Long, zone: String): String = Instant.ofEpochMilli(millis).atZone(ZoneId.of(zone))
    .format(secondStamp)

internal const val CUSTOM_TIME_ZONE_KEY = "__custom__"

internal val COMMON_TIME_ZONES: List<String> = listOf(
    "Asia/Shanghai",
    "Asia/Tokyo",
    "Asia/Singapore",
    "Asia/Hong_Kong",
    "Asia/Taipei",
    "UTC",
    "Europe/London",
    "Europe/Berlin",
    "America/New_York",
    "America/Los_Angeles",
    "Australia/Sydney",
)

internal fun parseHourMinute(raw: String): Pair<Int, Int> {
    val parsed = runCatching { LocalTime.parse(raw.trim()) }.getOrNull() ?: LocalTime.of(9, 0)
    return parsed.hour to parsed.minute
}

internal fun formatHourMinute(hour: Int, minute: Int): String = LocalTime.of(hour, minute).toString()

internal fun parseDateUtcMillis(raw: String): Long? =
    runCatching { LocalDate.parse(raw.trim()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()

internal fun formatDateFromUtcMillis(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()

internal fun TaskSchedule.preview(now: Instant = Instant.now()): List<String> =
    generateSequence(next(now)) { next(it) }.take(3).map { formattedInstant(it.toEpochMilli(), zone) }.toList()

internal fun scheduleFromFields(kindName: String, zone: String, time: String, date: String,
    weekdays: List<Int>, interval: String, cron: String, quietStart: String? = null, quietEnd: String? = null,
    catchUpMinutes: Int? = null): TaskSchedule? = runCatching {
    val kind = ScheduleKind.valueOf(kindName)
    val days = if (kind == ScheduleKind.WEEKLY) weekdays.sorted() else listOf(1)
    TaskSchedule(kind, zone.trim(), LocalTime.parse(time.trim()).toString(), date.trim(),
        weekday = days.first(), weekdays = days.toSet(),
        intervalMinutes = if (kind == ScheduleKind.INTERVAL) interval.toInt() else 60,
        cron = if (kind == ScheduleKind.CRON) cron.trim() else WEEKDAY_CRON,
        quiet = if (kind == ScheduleKind.ONCE || quietStart == null) null else
            QuietHours(LocalTime.parse(quietStart), LocalTime.parse(requireNotNull(quietEnd))),
        catchUpMinutes = catchUpMinutes)
}.getOrNull()

internal object AutomationUiKeys {
    const val NAME = "automation-name"
    const val PROMPT = "automation-prompt"
    const val CRON = "automation-cron"
    const val INTERVAL = "automation-interval"
    const val WINDOW = "automation-window"
    const val SAVE = "automation-save"
}

internal val automationWeekdays = listOf(
    io.github.bytejuno.thetacore.R.string.automation_monday, io.github.bytejuno.thetacore.R.string.automation_tuesday,
    io.github.bytejuno.thetacore.R.string.automation_wednesday, io.github.bytejuno.thetacore.R.string.automation_thursday,
    io.github.bytejuno.thetacore.R.string.automation_friday, io.github.bytejuno.thetacore.R.string.automation_saturday,
    io.github.bytejuno.thetacore.R.string.automation_sunday)

internal data class AutomationChoices(
    val catalog: io.github.bytejuno.thetacore.provider.ProviderCatalog,
    val personas: List<Pair<String?, String>>,
    val groups: List<io.github.bytejuno.thetacore.agent.ledger.SessionGroup> = emptyList(),
)

internal suspend fun loadAutomationChoices(host: io.github.bytejuno.thetacore.ThetaApplication): AutomationChoices {
    val (catalog, groups) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val c = host.providerSettings.readProviderCatalog()
        val g = runCatching { host.hostTools().sessionStore?.sessionMetadata?.listGroups().orEmpty() }.getOrDefault(emptyList())
        c to g
    }
    return AutomationChoices(catalog, host.plugins.activePromptData().personas.map { it.id to it.name }, groups)
}
