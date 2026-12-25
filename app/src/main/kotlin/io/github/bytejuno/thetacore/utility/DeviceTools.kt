package io.github.bytejuno.thetacore.utility

import android.content.ActivityNotFoundException
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*
import java.util.Calendar
import java.util.Locale

internal const val DEVICE_STATUS_TOOL_KEY = "host/device_status"
internal const val DEVICE_FLASHLIGHT_TOOL_KEY = "host/device_flashlight"
internal const val DEVICE_ALARM_TOOL_KEY = "host/device_alarm"
internal const val DEVICE_VOLUME_TOOL_KEY = "host/device_volume"
internal const val APP_INFO_TOOL_KEY = "host/app_info"

private const val MAX_ALARM_LABEL_CHARS = 120
private const val MAX_TIMER_SECONDS = 86_400
private const val MAX_PACKAGE_NAME_CHARS = 256
private const val MAX_APP_QUERY_CHARS = 120
private const val DEFAULT_APP_INFO_LIMIT = 5
private const val MAX_APP_INFO_LIMIT = 10

internal data class DeviceStatusSnapshot(
    val batteryPercent: Int? = null,
    val charging: Boolean? = null,
    val chargeSource: String = "unknown",
    val batteryTemperatureC: Double? = null,
    val networkConnected: Boolean = false,
    val networkTransport: String = "none",
    val networkMetered: Boolean? = null,
    val ringerMode: String = "unknown",
    val mediaVolumePercent: Int? = null,
    val ringVolumePercent: Int? = null,
    val alarmVolumePercent: Int? = null,
    val notificationVolumePercent: Int? = null,
    val brightnessPercent: Int? = null,
    val autoBrightness: Boolean? = null,
    val storageAvailableMb: Long? = null,
    val storageTotalMb: Long? = null,
    val flashlightAvailable: Boolean = false,
    val flashlightOn: Boolean? = null,
    val manufacturer: String = "",
    val model: String = "",
    val androidVersion: String = "",
    val sdkInt: Int = 0,
    val locale: String = "",
    val timeZone: String = "",
)

internal enum class FlashlightOutcome {
    TURNED_ON,
    TURNED_OFF,
    UNAVAILABLE,
    CAMERA_BUSY,
    DENIED,
}

internal data class AlarmRequest(
    val hour: Int,
    val minute: Int,
    val daysOfWeek: List<Int> = emptyList(),
    val label: String? = null,
    val vibrate: Boolean? = null,
    val skipUi: Boolean = false,
)

internal data class TimerRequest(
    val durationSeconds: Int,
    val label: String? = null,
    val skipUi: Boolean = false,
)

internal enum class AudioStreamKind(val id: String) {
    MEDIA("media"),
    RING("ring"),
    ALARM("alarm"),
    NOTIFICATION("notification");

    companion object {
        fun fromId(raw: String?): AudioStreamKind? =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase(Locale.ROOT) }
    }
}

internal enum class RingerModeKind(val id: String) {
    NORMAL("normal"),
    VIBRATE("vibrate"),
    SILENT("silent");

    companion object {
        fun fromId(raw: String?): RingerModeKind? =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase(Locale.ROOT) }
    }
}

internal data class VolumeStreamState(
    val stream: AudioStreamKind,
    val current: Int,
    val min: Int,
    val max: Int,
    val percent: Int,
)

internal data class VolumeSnapshot(
    val ringerMode: String,
    val streams: List<VolumeStreamState>,
)

internal enum class VolumeActionOutcome {
    APPLIED,
    UNAVAILABLE,
    DND_REQUIRED,
    DENIED,
}

internal data class VolumeChangeResult(
    val outcome: VolumeActionOutcome,
    val snapshot: VolumeSnapshot? = null,
)

internal data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
    val versionName: String?,
    val versionCode: Long,
    val enabled: Boolean,
    val isSystem: Boolean,
    val launchable: Boolean,
    val firstInstallTimeMs: Long,
    val lastUpdateTimeMs: Long,
    val targetSdk: Int,
    val minSdk: Int?,
)

internal fun percentToVolumeIndex(percent: Int, min: Int, max: Int): Int {
    if (max <= min) return min
    val clamped = percent.coerceIn(0, 100)
    return (min + ((clamped * (max - min) + 50) / 100)).coerceIn(min, max)
}

internal fun volumeIndexToPercent(current: Int, min: Int, max: Int): Int {
    if (max <= min) return if (current > 0) 100 else 0
    return (((current - min) * 100) / (max - min)).coerceIn(0, 100)
}

internal interface DeviceToolsBackend {
    fun readStatus(): DeviceStatusSnapshot
    fun isFlashlightAvailable(): Boolean
    fun isFlashlightOn(): Boolean?
    fun setFlashlight(enabled: Boolean): FlashlightOutcome
    fun setAlarm(request: AlarmRequest)
    fun setTimer(request: TimerRequest)
    fun readVolume(): VolumeSnapshot
    fun setStreamVolumePercent(stream: AudioStreamKind, percent: Int, showUi: Boolean): VolumeChangeResult
    fun adjustStreamVolume(stream: AudioStreamKind, directionUp: Boolean, showUi: Boolean): VolumeChangeResult
    fun setRingerMode(mode: RingerModeKind): VolumeChangeResult
    fun getAppInfo(packageName: String): InstalledAppInfo?
    fun searchAppInfo(query: String, limit: Int): List<InstalledAppInfo>
}

/** Converts ISO weekday (1=Monday .. 7=Sunday) to [Calendar] weekday constant. */
internal fun isoDayToCalendarDay(isoDay: Int): Int {
    require(isoDay in 1..7) { "Weekday must be in 1..7." }
    return if (isoDay == 7) Calendar.SUNDAY else isoDay + 1
}

private fun deviceSchema(json: String) = Json.parseToJsonElement(json).jsonObject

private fun deviceFailure(message: String, effect: ToolEffect = ToolEffect.NONE) =
    ToolResult(message, isError = true, effect = effect)

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.intVal(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

private fun JsonObject.boolVal(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

internal fun deviceTools(backend: DeviceToolsBackend, message: (Int) -> String): List<Tool> = listOf(
    object : Tool {
        override val id = "device_status"
        override val spec = ToolSpec(
            name = id,
            description = "Read current Android device status: battery level and charging state, network transport, ringer mode and audio volumes, screen brightness, available internal storage, flashlight availability, and device/OS info.",
            inputSchema = deviceSchema("""{"type":"object","additionalProperties":false}"""),
            risk = ToolRisk.READ,
            idempotent = true,
            parallelSafe = true,
            timeoutMs = 10_000,
        )

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            val status = try {
                backend.readStatus()
            } catch (_: Exception) {
                return deviceFailure(message(R.string.utility_device_status_failed))
            }
            val structured = buildJsonObject {
                putJsonObject("battery") {
                    status.batteryPercent?.let { put("percent", it) }
                    status.charging?.let { put("charging", it) }
                    put("source", status.chargeSource)
                    status.batteryTemperatureC?.let { put("temperature_c", it) }
                }
                putJsonObject("network") {
                    put("connected", status.networkConnected)
                    put("transport", status.networkTransport)
                    status.networkMetered?.let { put("metered", it) }
                }
                putJsonObject("audio") {
                    put("ringer_mode", status.ringerMode)
                    status.mediaVolumePercent?.let { put("media_percent", it) }
                    status.ringVolumePercent?.let { put("ring_percent", it) }
                    status.alarmVolumePercent?.let { put("alarm_percent", it) }
                    status.notificationVolumePercent?.let { put("notification_percent", it) }
                }
                putJsonObject("display") {
                    status.brightnessPercent?.let { put("brightness_percent", it) }
                    status.autoBrightness?.let { put("auto_brightness", it) }
                }
                putJsonObject("storage") {
                    status.storageAvailableMb?.let { put("available_mb", it) }
                    status.storageTotalMb?.let { put("total_mb", it) }
                }
                putJsonObject("flashlight") {
                    put("available", status.flashlightAvailable)
                    status.flashlightOn?.let { put("on", it) }
                }
                putJsonObject("device") {
                    if (status.manufacturer.isNotBlank()) put("manufacturer", status.manufacturer)
                    if (status.model.isNotBlank()) put("model", status.model)
                    if (status.androidVersion.isNotBlank()) put("android_version", status.androidVersion)
                    if (status.sdkInt > 0) put("sdk_int", status.sdkInt)
                    if (status.locale.isNotBlank()) put("locale", status.locale)
                    if (status.timeZone.isNotBlank()) put("timezone", status.timeZone)
                }
            }
            val summaryParts = buildList {
                status.batteryPercent?.let { pct ->
                    val chargeTag = if (status.charging == true) " (${status.chargeSource})" else ""
                    add("Battery $pct%$chargeTag")
                }
                add(if (status.networkConnected) "Network ${status.networkTransport}" else "Offline")
                if (status.storageAvailableMb != null && status.storageTotalMb != null) {
                    add("Storage ${status.storageAvailableMb}/${status.storageTotalMb} MB free")
                }
            }
            return ToolResult(
                text = summaryParts.joinToString(" · "),
                structured = structured,
                effect = ToolEffect.NONE,
            )
        }
    },
    object : Tool {
        override val id = "device_flashlight"
        override val spec = ToolSpec(
            name = id,
            description = "Turn the device flashlight (camera torch) on or off, or check whether a flashlight is available.",
            inputSchema = deviceSchema(
                """{"type":"object","properties":{"action":{"type":"string","enum":["on","off","status"]}},"required":["action"],"additionalProperties":false}""",
            ),
            risk = ToolRisk.DEVICE_CONTROL,
            idempotent = true,
            exclusiveResource = "flashlight",
            timeoutMs = 10_000,
        )

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            val action = args.str("action")?.trim()?.lowercase(Locale.ROOT)
                ?: return deviceFailure(message(R.string.utility_flashlight_invalid))
            return when (action) {
                "status" -> {
                    val available = backend.isFlashlightAvailable()
                    val on = if (available) backend.isFlashlightOn() else false
                    ToolResult(
                        text = message(
                            when {
                                !available -> R.string.utility_flashlight_unavailable
                                on == true -> R.string.utility_flashlight_on
                                on == false -> R.string.utility_flashlight_off
                                else -> R.string.utility_flashlight_ready
                            },
                        ),
                        structured = buildJsonObject {
                            put("available", available)
                            on?.let { put("on", it) }
                        },
                        effect = ToolEffect.NONE,
                    )
                }
                "on", "off" -> {
                    val enable = action == "on"
                    when (backend.setFlashlight(enable)) {
                        FlashlightOutcome.TURNED_ON -> ToolResult(
                            text = message(R.string.utility_flashlight_on),
                            structured = buildJsonObject { put("available", true); put("on", true) },
                            effect = ToolEffect.APPLIED,
                        )
                        FlashlightOutcome.TURNED_OFF -> ToolResult(
                            text = message(R.string.utility_flashlight_off),
                            structured = buildJsonObject { put("available", true); put("on", false) },
                            effect = ToolEffect.APPLIED,
                        )
                        FlashlightOutcome.UNAVAILABLE -> deviceFailure(message(R.string.utility_flashlight_unavailable))
                        FlashlightOutcome.CAMERA_BUSY -> deviceFailure(message(R.string.utility_flashlight_busy))
                        FlashlightOutcome.DENIED -> deviceFailure(message(R.string.utility_flashlight_denied))
                    }
                }
                else -> deviceFailure(message(R.string.utility_flashlight_invalid))
            }
        }
    },
    object : Tool {
        override val id = "device_alarm"
        override val spec = ToolSpec(
            name = id,
            description = "Set a system clock alarm or countdown timer via standard Android AlarmClock intents. Distinct from Theta's scheduled AI tasks. For set_alarm provide hour (0-23), optional minute (0-59), optional days_of_week (1=Mon..7=Sun), optional label, vibrate, skip_ui. For set_timer provide duration_seconds (1-86400), optional label, skip_ui.",
            inputSchema = deviceSchema(
                """{"type":"object","properties":{"action":{"type":"string","enum":["set_alarm","set_timer"]},"hour":{"type":"integer","minimum":0,"maximum":23},"minute":{"type":"integer","minimum":0,"maximum":59},"days_of_week":{"type":"array","items":{"type":"integer","minimum":1,"maximum":7}},"duration_seconds":{"type":"integer","minimum":1,"maximum":86400},"label":{"type":"string","maxLength":120},"vibrate":{"type":"boolean"},"skip_ui":{"type":"boolean"}},"required":["action"],"additionalProperties":false}""",
            ),
            risk = ToolRisk.DEVICE_CONTROL,
            idempotent = false,
            exclusiveResource = "alarm",
            timeoutMs = 10_000,
        )

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            val action = args.str("action")?.trim()?.lowercase(Locale.ROOT)
                ?: return deviceFailure(message(R.string.utility_alarm_invalid))
            val label = args.str("label")?.trim()?.takeIf { it.isNotEmpty() }
            if (label != null && (label.length > MAX_ALARM_LABEL_CHARS || label.any { it.isISOControl() })) {
                return deviceFailure(message(R.string.utility_alarm_invalid))
            }
            val skipUi = args.boolVal("skip_ui") ?: false
            return try {
                when (action) {
                    "set_alarm" -> {
                        val hour = args.intVal("hour")?.takeIf { it in 0..23 }
                            ?: return deviceFailure(message(R.string.utility_alarm_invalid))
                        val minute = (args.intVal("minute") ?: 0).takeIf { it in 0..59 }
                            ?: return deviceFailure(message(R.string.utility_alarm_invalid))
                        val days = if ("days_of_week" in args) {
                            val raw = args["days_of_week"] as? JsonArray
                                ?: return deviceFailure(message(R.string.utility_alarm_invalid))
                            val parsed = raw.map { el ->
                                (el as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..7 }
                                    ?: return deviceFailure(message(R.string.utility_alarm_invalid))
                            }.distinct().sorted()
                            parsed
                        } else emptyList()
                        val vibrate = args.boolVal("vibrate")
                        backend.setAlarm(AlarmRequest(hour, minute, days, label, vibrate, skipUi))
                        ToolResult(
                            text = message(R.string.utility_alarm_created),
                            structured = buildJsonObject {
                                put("action", "set_alarm")
                                put("hour", hour)
                                put("minute", minute)
                                if (days.isNotEmpty()) putJsonArray("days_of_week") { days.forEach { add(it) } }
                                label?.let { put("label", it) }
                                put("skip_ui", skipUi)
                            },
                            effect = ToolEffect.APPLIED,
                        )
                    }
                    "set_timer" -> {
                        val duration = args.intVal("duration_seconds")?.takeIf { it in 1..MAX_TIMER_SECONDS }
                            ?: return deviceFailure(message(R.string.utility_alarm_invalid))
                        backend.setTimer(TimerRequest(duration, label, skipUi))
                        ToolResult(
                            text = message(R.string.utility_timer_created),
                            structured = buildJsonObject {
                                put("action", "set_timer")
                                put("duration_seconds", duration)
                                label?.let { put("label", it) }
                                put("skip_ui", skipUi)
                            },
                            effect = ToolEffect.APPLIED,
                        )
                    }
                    else -> deviceFailure(message(R.string.utility_alarm_invalid))
                }
            } catch (_: ActivityNotFoundException) {
                deviceFailure(message(R.string.utility_alarm_missing))
            } catch (_: SecurityException) {
                deviceFailure(message(R.string.utility_alarm_denied))
            }
        }
    },
    object : Tool {
        override val id = "device_volume"
        override val spec = ToolSpec(
            name = id,
            description = "Inspect or adjust device audio stream volumes (media, ring, alarm, notification) and ringer mode (normal, vibrate, silent). Supports action='get', 'set_volume' (requires stream and percent 0-100), 'adjust' (requires stream and direction 'up'/'down'), and 'set_ringer_mode' (requires ringer_mode). Switching to silent mode may require Do Not Disturb access on Android.",
            inputSchema = deviceSchema(
                """{"type":"object","properties":{"action":{"type":"string","enum":["get","set_volume","adjust","set_ringer_mode"]},"stream":{"type":"string","enum":["media","ring","alarm","notification"]},"percent":{"type":"integer","minimum":0,"maximum":100},"direction":{"type":"string","enum":["up","down"]},"ringer_mode":{"type":"string","enum":["normal","vibrate","silent"]},"show_ui":{"type":"boolean"}},"required":["action"],"additionalProperties":false}""",
            ),
            risk = ToolRisk.DEVICE_CONTROL,
            idempotent = false,
            exclusiveResource = "audio_volume",
            timeoutMs = 10_000,
        )

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            val action = args.str("action")?.trim()?.lowercase(Locale.ROOT)
                ?: return deviceFailure(message(R.string.utility_volume_invalid))
            val showUi = args.boolVal("show_ui") ?: false
            return when (action) {
                "get" -> {
                    val snapshot = try {
                        backend.readVolume()
                    } catch (_: Exception) {
                        return deviceFailure(message(R.string.utility_volume_unavailable))
                    }
                    ToolResult(
                        text = formatVolumeSummary(snapshot),
                        structured = snapshot.toJson(),
                        effect = ToolEffect.NONE,
                    )
                }
                "set_volume" -> {
                    val stream = AudioStreamKind.fromId(args.str("stream"))
                        ?: return deviceFailure(message(R.string.utility_volume_invalid))
                    val percent = args.intVal("percent")?.takeIf { it in 0..100 }
                        ?: return deviceFailure(message(R.string.utility_volume_invalid))
                    val res = backend.setStreamVolumePercent(stream, percent, showUi)
                    volumeOutcomeResult(res, message)
                }
                "adjust" -> {
                    val stream = AudioStreamKind.fromId(args.str("stream"))
                        ?: return deviceFailure(message(R.string.utility_volume_invalid))
                    val dir = args.str("direction")?.trim()?.lowercase(Locale.ROOT)
                    val up = when (dir) {
                        "up" -> true
                        "down" -> false
                        else -> return deviceFailure(message(R.string.utility_volume_invalid))
                    }
                    val res = backend.adjustStreamVolume(stream, up, showUi)
                    volumeOutcomeResult(res, message)
                }
                "set_ringer_mode" -> {
                    val mode = RingerModeKind.fromId(args.str("ringer_mode"))
                        ?: return deviceFailure(message(R.string.utility_volume_invalid))
                    val res = backend.setRingerMode(mode)
                    volumeOutcomeResult(res, message)
                }
                else -> deviceFailure(message(R.string.utility_volume_invalid))
            }
        }
    },
    object : Tool {
        override val id = "app_info"
        override val spec = ToolSpec(
            name = id,
            description = "Inspect detailed metadata of an installed Android app via PackageManager: app name, version name/code, enabled and system flags, launchability, install/update timestamps, and target/min SDK. Provide either exact package_name or partial query (up to limit matches).",
            inputSchema = deviceSchema(
                """{"type":"object","properties":{"package_name":{"type":"string","minLength":1,"maxLength":256},"query":{"type":"string","minLength":1,"maxLength":120},"limit":{"type":"integer","minimum":1,"maximum":10}},"additionalProperties":false}""",
            ),
            risk = ToolRisk.READ,
            idempotent = true,
            parallelSafe = true,
            timeoutMs = 10_000,
        )

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            val pkg = args.str("package_name")?.trim()?.takeIf { it.isNotEmpty() }
            val query = args.str("query")?.trim()?.takeIf { it.isNotEmpty() }
            if (pkg == null && query == null) {
                return deviceFailure(message(R.string.utility_app_info_invalid))
            }
            if (pkg != null && (pkg.length > MAX_PACKAGE_NAME_CHARS || pkg.any { it.isISOControl() || it.isWhitespace() })) {
                return deviceFailure(message(R.string.utility_app_info_invalid))
            }
            if (query != null && (query.length > MAX_APP_QUERY_CHARS || query.any { it.isISOControl() })) {
                return deviceFailure(message(R.string.utility_app_info_invalid))
            }
            val limit = if ("limit" in args) {
                args.intVal("limit")?.takeIf { it in 1..MAX_APP_INFO_LIMIT }
                    ?: return deviceFailure(message(R.string.utility_app_info_invalid))
            } else DEFAULT_APP_INFO_LIMIT

            return try {
                if (pkg != null) {
                    val info = backend.getAppInfo(pkg)
                        ?: return deviceFailure(message(R.string.utility_app_info_not_found))
                    val ver = info.versionName?.takeIf { it.isNotBlank() } ?: info.versionCode.toString()
                    ToolResult(
                        text = "${info.appName} (${info.packageName}) v$ver",
                        structured = info.toJson(),
                        effect = ToolEffect.NONE,
                    )
                } else {
                    val matches = backend.searchAppInfo(requireNotNull(query), limit).take(limit)
                    if (matches.isEmpty()) {
                        return deviceFailure(message(R.string.utility_app_info_not_found))
                    }
                    val structured = buildJsonObject {
                        put("query", query)
                        put("count", matches.size)
                        putJsonArray("apps") { matches.forEach { add(it.toJson()) } }
                    }
                    val text = matches.joinToString("\n") { info ->
                        val ver = info.versionName?.takeIf { it.isNotBlank() } ?: info.versionCode.toString()
                        "${info.appName} (${info.packageName}) v$ver"
                    }
                    ToolResult(text = text, structured = structured, effect = ToolEffect.NONE)
                }
            } catch (_: Exception) {
                deviceFailure(message(R.string.utility_app_info_failed))
            }
        }
    },
)

private fun volumeOutcomeResult(result: VolumeChangeResult, message: (Int) -> String): ToolResult =
    when (result.outcome) {
        VolumeActionOutcome.APPLIED -> {
            val snap = result.snapshot
            ToolResult(
                text = snap?.let(::formatVolumeSummary) ?: message(R.string.utility_volume_updated),
                structured = snap?.toJson() ?: buildJsonObject { put("updated", true) },
                effect = ToolEffect.APPLIED,
            )
        }
        VolumeActionOutcome.DND_REQUIRED -> deviceFailure(message(R.string.utility_volume_dnd_required))
        VolumeActionOutcome.DENIED -> deviceFailure(message(R.string.utility_volume_denied))
        VolumeActionOutcome.UNAVAILABLE -> deviceFailure(message(R.string.utility_volume_unavailable))
    }

private fun formatVolumeSummary(snapshot: VolumeSnapshot): String {
    val parts = buildList {
        add("Ringer ${snapshot.ringerMode}")
        snapshot.streams.forEach { s -> add("${s.stream.id} ${s.percent}%") }
    }
    return parts.joinToString(" · ")
}

private fun VolumeSnapshot.toJson(): JsonObject = buildJsonObject {
    put("ringer_mode", ringerMode)
    putJsonObject("streams") {
        streams.forEach { s ->
            putJsonObject(s.stream.id) {
                put("current", s.current)
                put("min", s.min)
                put("max", s.max)
                put("percent", s.percent)
            }
        }
    }
}

private fun InstalledAppInfo.toJson(): JsonObject = buildJsonObject {
    put("package_name", packageName)
    put("app_name", appName)
    versionName?.let { put("version_name", it) }
    put("version_code", versionCode)
    put("enabled", enabled)
    put("is_system", isSystem)
    put("launchable", launchable)
    put("first_install_time_ms", firstInstallTimeMs)
    put("last_update_time_ms", lastUpdateTimeMs)
    put("target_sdk", targetSdk)
    minSdk?.let { put("min_sdk", it) }
}
