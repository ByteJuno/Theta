package io.github.bytejuno.thetacore.utility

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.ZoneId

internal const val DEVICE_SETTINGS_KEY = "host/device_settings"
internal const val DEVICE_SETTINGS_STATUS_KEY = "host/device_settings_status"
internal const val NEXT_ALARM_KEY = "host/next_alarm"

internal data class Brightness(val level: Int, val auto: Boolean) {
    init { require(level in 0..255) }
}

internal interface DeviceSettingsBackend {
    fun nextAlarm(): Long?
    fun canWrite(): Boolean
    fun brightness(): Brightness
    fun setLevel(value: Int)
    fun setAutomatic(value: Boolean)
    fun supportsHotspot(): Boolean
    suspend fun hotspotState(expected: Boolean? = null): Boolean
    suspend fun hotspot(enabled: Boolean): Int
    fun show(action: String)
}

private val panels = setOf("show_alarms", "show_timers", "show_display", "show_network", "show_bluetooth", "show_internet")

private const val HOTSPOT_SOURCE = "Android TetheringManager"

internal fun settingsTools(
    backend: DeviceSettingsBackend,
    hotspotTimeoutMs: Long = 20_000,
    stateTimeoutMs: Long = 2_000,
    confirmationTimeoutMs: Long = 4_000,
): List<Tool> = listOf(
    object : Tool {
        override val id = "next_alarm"
        override val spec = ToolSpec(id, "Query the next alarm clock time reported by Android for the current user. This is not a complete alarm list.",
            Json.parseToJsonElement("""{"type":"object","properties":{},"additionalProperties":false}""").jsonObject,
            risk = ToolRisk.READ, idempotent = true, timeoutMs = 5_000L)
        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            if (args.isNotEmpty() || env.unattended) return ToolResult("Expected an attended request without arguments", isError = true, effect = ToolEffect.NONE)
            return try {
                val next = backend.nextAlarm()
                val doc = buildJsonObject {
                    put("source", "Android AlarmManager")
                    put("scheduled", next != null)
                    if (next != null) {
                        put("trigger_ms", next)
                        put("local_time", Instant.ofEpochMilli(next).atZone(ZoneId.systemDefault()).toString())
                    }
                }
                ToolResult(doc.toString(), structured = doc, effect = ToolEffect.NONE)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { ToolResult("Alarm status unavailable", isError = true, effect = ToolEffect.NONE) }
        }
    },
    object : Tool {
        override val id = "device_settings_status"
        override val spec = ToolSpec(id,
            "Read Android screen brightness (percent and automatic mode) or whether Wi-Fi internet tethering is active on Android 16+. A tethering reading does not report local-only hotspots, client details or credentials.",
            Json.parseToJsonElement("""{"type":"object","properties":{"setting":{"type":"string","enum":["brightness","hotspot"]}},"required":["setting"],"additionalProperties":false}""").jsonObject,
            risk = ToolRisk.READ, idempotent = true, timeoutMs = 5_000L)

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = withContext(Dispatchers.IO) {
            fun failed(message: String) = ToolResult(message, isError = true, effect = ToolEffect.NONE)
            if (env.unattended) return@withContext failed("Device settings require an attended session")
            val setting = (args["setting"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (args.keys != setOf("setting")) return@withContext failed("Choose brightness or hotspot")
            try {
                val data = when (setting) {
                    "brightness" -> {
                        val value = backend.brightness()
                        buildJsonObject {
                            put("source", "Android Settings")
                            put("automatic", value.auto)
                            put("percent", (value.level * 100 + 127) / 255)
                        }
                    }
                    "hotspot" -> {
                        if (!backend.supportsHotspot()) return@withContext failed("Hotspot status requires Android 16 or newer. Use show_network.")
                        val enabled = withTimeoutOrNull(stateTimeoutMs) { backend.hotspotState() }
                            ?: return@withContext failed("Hotspot status is unavailable. Check Android settings.")
                        buildJsonObject {
                            put("source", HOTSPOT_SOURCE)
                            put("enabled", enabled)
                        }
                    }
                    else -> return@withContext failed("Choose brightness or hotspot")
                }
                ToolResult(data.toString(), structured = data, effect = ToolEffect.NONE)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { failed("System setting unavailable. Check Android settings.") }
        }
    },
    object : Tool {
        override val id = "device_settings"
        override val spec = ToolSpec(id,
            "Open a system panel for manual changes, set manual screen brightness (percent 1-100), enable automatic brightness or start/stop a Wi-Fi hotspot on Android 16+. A panel is not a confirmed change. Direct changes require system permission and user review. Never retry uncertain changes automatically.",
            Json.parseToJsonElement("""{"type":"object","properties":{
                "action":{"type":"string","enum":["show_alarms","show_timers","show_display","show_network","show_bluetooth","show_internet","brightness","auto_brightness","hotspot_on","hotspot_off"]},
                "percent":{"type":"integer","minimum":1,"maximum":100}},"required":["action"],"additionalProperties":false}""").jsonObject,
            risk = ToolRisk.DEVICE_CONTROL, idempotent = false, parallelSafe = false, exclusiveResource = "device-settings", timeoutMs = 30_000L)

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = withContext(Dispatchers.IO) {
            var submitted = false
            fun failed(message: String) = ToolResult(if (submitted) "Change unconfirmed. Check Android settings before retrying." else message,
                isError = true, effect = if (submitted) ToolEffect.UNKNOWN else ToolEffect.NONE)
            fun success(result: JsonObject) = ToolResult(result.toString(), structured = result,
                effect = if (submitted) ToolEffect.APPLIED else ToolEffect.NONE)
            if (env.unattended) return@withContext failed("Device settings require an attended session")
            try {
                val action = (args["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                require(args.keys == if (action == "brightness") setOf("action", "percent") else setOf("action"))
                if (action != null && action in panels) {
                    backend.show(action)
                    submitted = true
                    return@withContext success(buildJsonObject {
                        put("opened", action)
                        put("settings_changed", false)
                    })
                }
                if (action == "hotspot_on" || action == "hotspot_off") {
                    if (!backend.supportsHotspot()) return@withContext failed("Use show_network to manage tethering on this Android version")
                    if (!backend.canWrite()) return@withContext failed("Allow modifying system settings or use show_network")
                    val enabled = action == "hotspot_on"
                    val before = try { withTimeoutOrNull(stateTimeoutMs) { backend.hotspotState() } }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { null }
                    fun observed(changed: Boolean) = success(buildJsonObject {
                        put("action", action)
                        put("enabled", enabled)
                        put("changed", changed)
                        put("confirmed_by", HOTSPOT_SOURCE)
                    })
                    if (before == enabled) return@withContext observed(changed = false)
                    currentCoroutineContext().ensureActive()
                    val code = withTimeoutOrNull(hotspotTimeoutMs) {
                        submitted = true
                        backend.hotspot(enabled)
                    } ?: return@withContext failed("Hotspot request timed out")
                    if (code != 0) {
                        submitted = false
                        return@withContext failed("Android rejected the hotspot request (code $code). Use show_network.")
                    }
                    val after = withTimeoutOrNull(confirmationTimeoutMs) { backend.hotspotState(expected = enabled) }
                    if (after != enabled) return@withContext failed("Hotspot state could not be confirmed")
                    return@withContext observed(changed = true)
                }
                require(action == "brightness" || action == "auto_brightness")
                val automatic = action == "auto_brightness"
                val percent = if (automatic) null else requireNotNull((args["percent"] as? JsonPrimitive)
                    ?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..100 })
                if (!backend.canWrite()) return@withContext failed("Allow modifying system settings or use show_display")
                val before = backend.brightness()
                val desired = percent?.let { (it * 255 + 50) / 100 }
                currentCoroutineContext().ensureActive()
                if (before.auto != automatic) {
                    submitted = true
                    backend.setAutomatic(automatic)
                }
                if (desired != null && (before.auto || before.level != desired)) {
                    submitted = true
                    backend.setLevel(desired)
                }
                val after = backend.brightness()
                check(after.auto == automatic && (desired == null || desired == after.level))
                success(buildJsonObject {
                    put("automatic", after.auto)
                    put("percent", (after.level * 100 + 127) / 255)
                    put("changed", submitted)
                })
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: IllegalArgumentException) { failed("Check action and percent") }
            catch (_: SecurityException) { failed("System access denied") }
            catch (_: Exception) { failed("System panel or setting unavailable") }
        }
    },
)
