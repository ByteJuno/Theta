package io.github.bytejuno.thetacore.utility

import android.content.ActivityNotFoundException
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.automation.TaskToolGroup
import io.github.bytejuno.thetacore.automation.TaskToolScope
import io.github.bytejuno.thetacore.chat.builtinTitleForKey
import io.github.bytejuno.thetacore.chat.timelineToolIconRes
import io.github.bytejuno.thetacore.chat.toolTimelineArgPreview
import io.github.bytejuno.thetacore.plugin.HostToolBridgeRoot
import io.github.bytejuno.thetacore.plugin.PluginExecutionBudget
import io.github.bytejuno.thetacore.plugin.openTestStore
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.Calendar

class DeviceToolsTest {
    private class FakeDeviceBackend : DeviceToolsBackend {
        var snapshot = DeviceStatusSnapshot(
            batteryPercent = 82,
            charging = true,
            chargeSource = "usb",
            batteryTemperatureC = 31.5,
            networkConnected = true,
            networkTransport = "wifi",
            networkMetered = false,
            ringerMode = "normal",
            mediaVolumePercent = 60,
            ringVolumePercent = 80,
            alarmVolumePercent = 100,
            notificationVolumePercent = 50,
            brightnessPercent = 45,
            autoBrightness = true,
            storageAvailableMb = 42_000,
            storageTotalMb = 128_000,
            flashlightAvailable = true,
            flashlightOn = false,
            manufacturer = "TestOEM",
            model = "ThetaPhone",
            androidVersion = "14",
            sdkInt = 34,
            locale = "zh-CN",
            timeZone = "Asia/Shanghai",
        )
        var statusFailure: RuntimeException? = null
        var torchOutcome: FlashlightOutcome? = null
        var torchOn: Boolean = false
        var torchAvailable: Boolean = true
        val alarms = mutableListOf<AlarmRequest>()
        val timers = mutableListOf<TimerRequest>()
        var alarmFailure: RuntimeException? = null
        var ringerMode: String = "normal"
        val streamLevels = mutableMapOf(
            AudioStreamKind.MEDIA to 9,
            AudioStreamKind.RING to 6,
            AudioStreamKind.ALARM to 7,
            AudioStreamKind.NOTIFICATION to 5,
        )
        val streamMax = mapOf(
            AudioStreamKind.MEDIA to 15,
            AudioStreamKind.RING to 7,
            AudioStreamKind.ALARM to 7,
            AudioStreamKind.NOTIFICATION to 7,
        )
        var volumeOverrideOutcome: VolumeActionOutcome? = null
        var volumeReadFailure: RuntimeException? = null
        val apps = mutableListOf(
            InstalledAppInfo(
                packageName = "com.example.notes",
                appName = "Notes",
                versionName = "2.4.1",
                versionCode = 20401L,
                enabled = true,
                isSystem = false,
                launchable = true,
                firstInstallTimeMs = 1_700_000_000_000L,
                lastUpdateTimeMs = 1_750_000_000_000L,
                targetSdk = 35,
                minSdk = 26,
            ),
            InstalledAppInfo(
                packageName = "com.android.settings",
                appName = "Settings",
                versionName = "15",
                versionCode = 35L,
                enabled = true,
                isSystem = true,
                launchable = true,
                firstInstallTimeMs = 1_600_000_000_000L,
                lastUpdateTimeMs = 1_700_000_000_000L,
                targetSdk = 35,
                minSdk = 35,
            ),
        )
        var appInfoFailure: RuntimeException? = null

        override fun readStatus(): DeviceStatusSnapshot {
            statusFailure?.let { throw it }
            return snapshot
        }

        override fun isFlashlightAvailable(): Boolean = torchAvailable
        override fun isFlashlightOn(): Boolean = torchOn
        override fun setFlashlight(enabled: Boolean): FlashlightOutcome {
            torchOutcome?.let { return it }
            if (!torchAvailable) return FlashlightOutcome.UNAVAILABLE
            torchOn = enabled
            return if (enabled) FlashlightOutcome.TURNED_ON else FlashlightOutcome.TURNED_OFF
        }

        override fun setAlarm(request: AlarmRequest) {
            alarmFailure?.let { throw it }
            alarms += request
        }

        override fun setTimer(request: TimerRequest) {
            alarmFailure?.let { throw it }
            timers += request
        }

        override fun readVolume(): VolumeSnapshot {
            volumeReadFailure?.let { throw it }
            return VolumeSnapshot(
                ringerMode = ringerMode,
                streams = AudioStreamKind.entries.map { kind ->
                    val max = streamMax.getValue(kind)
                    val cur = streamLevels.getValue(kind)
                    VolumeStreamState(kind, cur, 0, max, volumeIndexToPercent(cur, 0, max))
                },
            )
        }

        override fun setStreamVolumePercent(stream: AudioStreamKind, percent: Int, showUi: Boolean): VolumeChangeResult {
            volumeOverrideOutcome?.let { return VolumeChangeResult(it) }
            val max = streamMax.getValue(stream)
            streamLevels[stream] = percentToVolumeIndex(percent, 0, max)
            return VolumeChangeResult(VolumeActionOutcome.APPLIED, readVolume())
        }

        override fun adjustStreamVolume(stream: AudioStreamKind, directionUp: Boolean, showUi: Boolean): VolumeChangeResult {
            volumeOverrideOutcome?.let { return VolumeChangeResult(it) }
            val max = streamMax.getValue(stream)
            val cur = streamLevels.getValue(stream)
            streamLevels[stream] = (cur + if (directionUp) 1 else -1).coerceIn(0, max)
            return VolumeChangeResult(VolumeActionOutcome.APPLIED, readVolume())
        }

        override fun setRingerMode(mode: RingerModeKind): VolumeChangeResult {
            volumeOverrideOutcome?.let { return VolumeChangeResult(it) }
            ringerMode = mode.id
            return VolumeChangeResult(VolumeActionOutcome.APPLIED, readVolume())
        }

        override fun getAppInfo(packageName: String): InstalledAppInfo? {
            appInfoFailure?.let { throw it }
            return apps.firstOrNull { it.packageName == packageName }
        }

        override fun searchAppInfo(query: String, limit: Int): List<InstalledAppInfo> {
            appInfoFailure?.let { throw it }
            val q = query.lowercase()
            return apps.filter {
                it.packageName.lowercase().contains(q) || it.appName.lowercase().contains(q)
            }.take(limit)
        }
    }

    private val env = ToolEnv("run-1", "session-1", "call-1", false, { _, _ -> })

    @Test fun deviceStatusReturnsStructuredSnapshotAndHandlesErrors() = runBlocking {
        val backend = FakeDeviceBackend()
        val tool = deviceTools(backend, Int::toString).first { it.id == "device_status" }

        val ok = tool.call(buildJsonObject {}, env)
        assertFalse(ok.isError)
        assertEquals(ToolEffect.NONE, ok.effect)
        assertTrue(ok.text.contains("82%"))
        assertTrue(ok.text.contains("wifi"))
        val json = ok.structured as JsonObject
        assertEquals(82, json.getValue("battery").jsonObject.getValue("percent").jsonPrimitive.int)
        assertTrue(json.getValue("battery").jsonObject.getValue("charging").jsonPrimitive.boolean)
        assertEquals("wifi", json.getValue("network").jsonObject.getValue("transport").jsonPrimitive.content)
        assertEquals(42_000L, json.getValue("storage").jsonObject.getValue("available_mb").jsonPrimitive.long)
        assertEquals("ThetaPhone", json.getValue("device").jsonObject.getValue("model").jsonPrimitive.content)

        backend.statusFailure = IllegalStateException("sensor error")
        val fail = tool.call(buildJsonObject {}, env)
        assertTrue(fail.isError)
        assertEquals(R.string.utility_device_status_failed.toString(), fail.text)
    }

    @Test fun flashlightSupportsStatusOnOffAndHardwareErrors() = runBlocking {
        val backend = FakeDeviceBackend()
        val tool = deviceTools(backend, Int::toString).first { it.id == "device_flashlight" }

        val status0 = tool.call(buildJsonObject { put("action", "status") }, env)
        assertFalse(status0.isError)
        assertEquals(ToolEffect.NONE, status0.effect)
        assertFalse((status0.structured as JsonObject).getValue("on").jsonPrimitive.boolean)

        val on = tool.call(buildJsonObject { put("action", "on") }, env)
        assertFalse(on.isError)
        assertEquals(ToolEffect.APPLIED, on.effect)
        assertTrue(backend.torchOn)

        val off = tool.call(buildJsonObject { put("action", "off") }, env)
        assertFalse(off.isError)
        assertEquals(ToolEffect.APPLIED, off.effect)
        assertFalse(backend.torchOn)

        backend.torchOutcome = FlashlightOutcome.CAMERA_BUSY
        val busy = tool.call(buildJsonObject { put("action", "on") }, env)
        assertTrue(busy.isError)
        assertEquals(ToolEffect.NONE, busy.effect)
        assertEquals(R.string.utility_flashlight_busy.toString(), busy.text)

        backend.torchOutcome = FlashlightOutcome.UNAVAILABLE
        val unavail = tool.call(buildJsonObject { put("action", "on") }, env)
        assertTrue(unavail.isError)
        assertEquals(R.string.utility_flashlight_unavailable.toString(), unavail.text)
    }

    @Test fun alarmAndTimerValidateInputsConvertWeekdaysAndHandleIntentFailures() = runBlocking {
        assertEquals(Calendar.MONDAY, isoDayToCalendarDay(1))
        assertEquals(Calendar.SATURDAY, isoDayToCalendarDay(6))
        assertEquals(Calendar.SUNDAY, isoDayToCalendarDay(7))

        val backend = FakeDeviceBackend()
        val tool = deviceTools(backend, Int::toString).first { it.id == "device_alarm" }

        val alarm = tool.call(buildJsonObject {
            put("action", "set_alarm")
            put("hour", 7)
            put("minute", 30)
            putJsonArray("days_of_week") { add(5); add(1); add(1) }
            put("label", "Morning workout")
            put("vibrate", true)
            put("skip_ui", true)
        }, env)
        assertFalse(alarm.isError)
        assertEquals(ToolEffect.APPLIED, alarm.effect)
        assertEquals(AlarmRequest(7, 30, listOf(1, 5), "Morning workout", true, true), backend.alarms.single())

        val timer = tool.call(buildJsonObject {
            put("action", "set_timer")
            put("duration_seconds", 600)
            put("label", "Steep tea")
        }, env)
        assertFalse(timer.isError)
        assertEquals(ToolEffect.APPLIED, timer.effect)
        assertEquals(TimerRequest(600, "Steep tea", false), backend.timers.single())

        // Invalid inputs are rejected cleanly without firing intents.
        assertTrue(tool.call(buildJsonObject { put("action", "set_alarm"); put("hour", 25) }, env).isError)
        assertTrue(tool.call(buildJsonObject { put("action", "set_alarm"); put("hour", 7); put("minute", 70) }, env).isError)
        assertTrue(tool.call(buildJsonObject { put("action", "set_timer"); put("duration_seconds", 0) }, env).isError)
        assertTrue(tool.call(buildJsonObject { put("action", "set_timer"); put("duration_seconds", 90_000) }, env).isError)

        backend.alarmFailure = ActivityNotFoundException("no clock")
        val missing = tool.call(buildJsonObject { put("action", "set_timer"); put("duration_seconds", 60) }, env)
        assertTrue(missing.isError)
        assertEquals(ToolEffect.NONE, missing.effect)
        assertEquals(R.string.utility_alarm_missing.toString(), missing.text)

        backend.alarmFailure = SecurityException("blocked")
        val denied = tool.call(buildJsonObject { put("action", "set_alarm"); put("hour", 8) }, env)
        assertTrue(denied.isError)
        assertEquals(R.string.utility_alarm_denied.toString(), denied.text)
    }

    @Test fun taskToolGroupsAndTitlesClassifyNewDeviceTools() = runBlocking {
        val dir = Files.createTempDirectory("device-tools-scope").toFile()
        val budget = PluginExecutionBudget()
        try {
            openTestStore(dir).use { store ->
                val host = HostToolBridgeRoot(budget).initialize(
                    utilityTools = deviceTools(FakeDeviceBackend(), Int::toString),
                ) { store }
                val catalog = host.catalog.freeze("scope-check").values.associateBy { it.toolKey }
                val readScope = TaskToolScope(setOf(TaskToolGroup.DEVICE_READ))
                val actionScope = TaskToolScope(setOf(TaskToolGroup.DEVICE_ACTION))

                assertTrue(readScope.allows(catalog.getValue(DEVICE_STATUS_TOOL_KEY)))
                assertTrue(readScope.allows(catalog.getValue(APP_INFO_TOOL_KEY)))
                assertFalse(readScope.allows(catalog.getValue(DEVICE_FLASHLIGHT_TOOL_KEY)))
                assertFalse(readScope.allows(catalog.getValue(DEVICE_ALARM_TOOL_KEY)))
                assertFalse(readScope.allows(catalog.getValue(DEVICE_VOLUME_TOOL_KEY)))

                assertFalse(actionScope.allows(catalog.getValue(DEVICE_STATUS_TOOL_KEY)))
                assertFalse(actionScope.allows(catalog.getValue(APP_INFO_TOOL_KEY)))
                assertTrue(actionScope.allows(catalog.getValue(DEVICE_FLASHLIGHT_TOOL_KEY)))
                assertTrue(actionScope.allows(catalog.getValue(DEVICE_ALARM_TOOL_KEY)))
                assertTrue(actionScope.allows(catalog.getValue(DEVICE_VOLUME_TOOL_KEY)))

                assertEquals(R.string.chat_builtin_device_status, builtinTitleForKey(DEVICE_STATUS_TOOL_KEY))
                assertEquals(R.string.chat_builtin_device_flashlight, builtinTitleForKey(DEVICE_FLASHLIGHT_TOOL_KEY))
                assertEquals(R.string.chat_builtin_device_alarm, builtinTitleForKey(DEVICE_ALARM_TOOL_KEY))
                assertEquals(R.string.chat_builtin_device_volume, builtinTitleForKey(DEVICE_VOLUME_TOOL_KEY))
                assertEquals(R.string.chat_builtin_app_info, builtinTitleForKey(APP_INFO_TOOL_KEY))
                assertEquals(R.drawable.ic_settings_device, timelineToolIconRes(DEVICE_STATUS_TOOL_KEY))
                assertEquals(R.drawable.ic_settings_device, timelineToolIconRes(DEVICE_FLASHLIGHT_TOOL_KEY))
                assertEquals(R.drawable.ic_settings_device, timelineToolIconRes(DEVICE_ALARM_TOOL_KEY))
                assertEquals(R.drawable.ic_settings_device, timelineToolIconRes(DEVICE_VOLUME_TOOL_KEY))
                assertEquals(R.drawable.ic_settings_device, timelineToolIconRes(APP_INFO_TOOL_KEY))
                assertEquals("set_volume · media", toolTimelineArgPreview(DEVICE_VOLUME_TOOL_KEY, """{"action":"set_volume","stream":"media","percent":50}"""))
                assertEquals("com.example.notes", toolTimelineArgPreview(APP_INFO_TOOL_KEY, """{"package_name":"com.example.notes"}"""))
            }
        } finally {
            budget.close()
            dir.deleteRecursively()
        }
    }

    @Test fun deviceVolumeSupportsGetSetAdjustRingerAndDndErrors() = runBlocking {
        assertEquals(0, percentToVolumeIndex(0, 0, 15))
        assertEquals(8, percentToVolumeIndex(50, 0, 15))
        assertEquals(15, percentToVolumeIndex(100, 0, 15))
        assertEquals(60, volumeIndexToPercent(9, 0, 15))

        val backend = FakeDeviceBackend()
        val tool = deviceTools(backend, Int::toString).first { it.id == "device_volume" }

        val getRes = tool.call(buildJsonObject { put("action", "get") }, env)
        assertFalse(getRes.isError)
        assertEquals(ToolEffect.NONE, getRes.effect)
        val getJson = getRes.structured as JsonObject
        assertEquals("normal", getJson.getValue("ringer_mode").jsonPrimitive.content)
        assertEquals(60, getJson.getValue("streams").jsonObject.getValue("media").jsonObject.getValue("percent").jsonPrimitive.int)

        val setRes = tool.call(buildJsonObject {
            put("action", "set_volume")
            put("stream", "media")
            put("percent", 100)
        }, env)
        assertFalse(setRes.isError)
        assertEquals(ToolEffect.APPLIED, setRes.effect)
        assertEquals(15, backend.streamLevels[AudioStreamKind.MEDIA])

        val downRes = tool.call(buildJsonObject {
            put("action", "adjust")
            put("stream", "media")
            put("direction", "down")
        }, env)
        assertFalse(downRes.isError)
        assertEquals(ToolEffect.APPLIED, downRes.effect)
        assertEquals(14, backend.streamLevels[AudioStreamKind.MEDIA])

        val ringerRes = tool.call(buildJsonObject {
            put("action", "set_ringer_mode")
            put("ringer_mode", "vibrate")
        }, env)
        assertFalse(ringerRes.isError)
        assertEquals(ToolEffect.APPLIED, ringerRes.effect)
        assertEquals("vibrate", backend.ringerMode)

        // Invalid parameters rejected cleanly.
        assertTrue(tool.call(buildJsonObject { put("action", "set_volume"); put("stream", "media"); put("percent", 120) }, env).isError)
        assertTrue(tool.call(buildJsonObject { put("action", "adjust"); put("stream", "media"); put("direction", "sideways") }, env).isError)
        assertTrue(tool.call(buildJsonObject { put("action", "set_ringer_mode"); put("ringer_mode", "loud") }, env).isError)

        // DND policy error maps clearly without side effects.
        backend.volumeOverrideOutcome = VolumeActionOutcome.DND_REQUIRED
        val dnd = tool.call(buildJsonObject { put("action", "set_ringer_mode"); put("ringer_mode", "silent") }, env)
        assertTrue(dnd.isError)
        assertEquals(ToolEffect.NONE, dnd.effect)
        assertEquals(R.string.utility_volume_dnd_required.toString(), dnd.text)
    }

    @Test fun appInfoSupportsExactLookupQuerySearchAndErrorHandling() = runBlocking {
        val backend = FakeDeviceBackend()
        val tool = deviceTools(backend, Int::toString).first { it.id == "app_info" }

        val exact = tool.call(buildJsonObject { put("package_name", "com.example.notes") }, env)
        assertFalse(exact.isError)
        assertEquals(ToolEffect.NONE, exact.effect)
        assertTrue(exact.text.contains("Notes"))
        val exactJson = exact.structured as JsonObject
        assertEquals("2.4.1", exactJson.getValue("version_name").jsonPrimitive.content)
        assertEquals(20401L, exactJson.getValue("version_code").jsonPrimitive.long)
        assertFalse(exactJson.getValue("is_system").jsonPrimitive.boolean)
        assertTrue(exactJson.getValue("launchable").jsonPrimitive.boolean)

        val missing = tool.call(buildJsonObject { put("package_name", "com.missing.app") }, env)
        assertTrue(missing.isError)
        assertEquals(R.string.utility_app_info_not_found.toString(), missing.text)

        val search = tool.call(buildJsonObject { put("query", "settings"); put("limit", 3) }, env)
        assertFalse(search.isError)
        val searchJson = search.structured as JsonObject
        assertEquals(1, searchJson.getValue("count").jsonPrimitive.int)
        assertEquals("com.android.settings", searchJson.getValue("apps").jsonArray.single().jsonObject.getValue("package_name").jsonPrimitive.content)

        // Validation errors.
        assertTrue(tool.call(buildJsonObject {}, env).isError)
        assertTrue(tool.call(buildJsonObject { put("package_name", "bad package") }, env).isError)
        assertTrue(tool.call(buildJsonObject { put("query", "notes"); put("limit", 99) }, env).isError)

        backend.appInfoFailure = IllegalStateException("pm failed")
        val failed = tool.call(buildJsonObject { put("package_name", "com.example.notes") }, env)
        assertTrue(failed.isError)
        assertEquals(R.string.utility_app_info_failed.toString(), failed.text)
    }
}
