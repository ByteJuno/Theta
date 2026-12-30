package io.github.bytejuno.thetacore.automation

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val minuteStamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm VV")
private val localMinuteStamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
private val secondStamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss VV")

internal fun formattedInstant(millis: Long, zone: String, includeZone: Boolean = true): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.of(zone)).format(if (includeZone) minuteStamp else localMinuteStamp)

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

internal fun TaskSchedule.preview(now: Instant = Instant.now(), includeZone: Boolean = true): List<String> =
    generateSequence(next(now)) { next(it) }.take(3).map { formattedInstant(it.toEpochMilli(), zone, includeZone) }.toList()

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

internal const val DEFAULT_EVENT_PLACEHOLDER_TIME = "09:00"
internal const val DEFAULT_BATTERY_PERCENT = 20

internal fun eventTriggerFromFields(
    kindName: String,
    edgeName: String,
    batteryPercent: String,
    networkTransportName: String,
    packageFilter: String,
    textContains: String,
    cooldownMinutes: String,
    maxTriggers: String,
): TaskEventTrigger? = runCatching {
    val kind = EventTriggerKind.valueOf(kindName)
    val edge = runCatching { TriggerEdge.valueOf(edgeName) }.getOrNull()
        ?.takeIf { it in kind.allowedEdges() } ?: kind.defaultEdge()
    val battery = if (kind == EventTriggerKind.BATTERY_LEVEL) batteryPercent.trim().toInt() else DEFAULT_BATTERY_PERCENT
    val transport = if (kind == EventTriggerKind.NETWORK) {
        NetworkTransportFilter.valueOf(networkTransportName)
    } else NetworkTransportFilter.WIFI
    val cooldown = cooldownMinutes.trim().toInt()
    val max = maxTriggers.trim().takeIf { it.isNotEmpty() }?.toInt()
    TaskEventTrigger(
        kind = kind,
        edge = edge,
        batteryPercent = battery,
        networkTransport = transport,
        packageFilter = if (kind == EventTriggerKind.NOTIFICATION || kind == EventTriggerKind.FOREGROUND_APP || kind == EventTriggerKind.SHARED_CONTENT) packageFilter.trim() else "",
        textContains = if (kind == EventTriggerKind.NOTIFICATION || kind == EventTriggerKind.BLUETOOTH || kind == EventTriggerKind.SHARED_CONTENT) textContains.trim() else "",
        cooldownMinutes = cooldown,
        maxTriggers = max,
    ).takeIf { it.isConfigurationComplete() }
}.getOrNull()

internal fun eventScheduleFromFields(
    zone: String,
    quietStart: String? = null,
    quietEnd: String? = null,
): TaskSchedule? = runCatching {
    TaskSchedule(
        kind = ScheduleKind.DAILY,
        zone = zone.trim(),
        time = DEFAULT_EVENT_PLACEHOLDER_TIME,
        quiet = if (quietStart == null) null else QuietHours(LocalTime.parse(quietStart), LocalTime.parse(requireNotNull(quietEnd))),
    )
}.getOrNull()

internal object AutomationUiKeys {
    const val NAME = "automation-name"
    const val PROMPT = "automation-prompt"
    const val CRON = "automation-cron"
    const val INTERVAL = "automation-interval"
    const val WINDOW = "automation-window"
    const val SAVE = "automation-save"
    const val EVENT_BATTERY = "automation-event-battery"
    const val EVENT_PACKAGE = "automation-event-package"
    const val EVENT_TEXT = "automation-event-text"
    const val EVENT_COOLDOWN = "automation-event-cooldown"
    const val EVENT_MAX_TRIGGERS = "automation-event-max-triggers"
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
