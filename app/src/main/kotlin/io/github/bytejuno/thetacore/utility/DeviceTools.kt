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

private const val MAX_ALARM_LABEL_CHARS = 120
private const val MAX_TIMER_SECONDS = 86_400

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

internal interface DeviceToolsBackend {
    fun readStatus(): DeviceStatusSnapshot
    fun isFlashlightAvailable(): Boolean
    fun isFlashlightOn(): Boolean?
    fun setFlashlight(enabled: Boolean): FlashlightOutcome
    fun setAlarm(request: AlarmRequest)
    fun setTimer(request: TimerRequest)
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
)
