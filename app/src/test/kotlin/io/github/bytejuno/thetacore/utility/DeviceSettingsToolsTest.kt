package io.github.bytejuno.thetacore.utility

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DeviceSettingsToolsTest {
    private val env = ToolEnv("run", "s", "c", false, { _, _ -> })
    private val bg = ToolEnv("run", "s", "c", true, { _, _ -> })
    private var value = Brightness(204, true)
    private var granted = true
    private var supported = true
    private var ignoreLevel = false
    private var next: Long? = 1_800_000_000_000L
    private var result: suspend () -> Int = { 0 }
    private val events = mutableListOf<String>()
    private val backend = object : DeviceSettingsBackend {
        override fun nextAlarm() = next
        override fun canWrite() = granted
        override fun brightness() = value
        override fun setLevel(value: Int) {
            events += "level $value"
            if (!ignoreLevel) this@DeviceSettingsToolsTest.value = brightness().copy(level = value)
        }
        override fun setAutomatic(value: Boolean) {
            events += "auto $value"
            this@DeviceSettingsToolsTest.value = brightness().copy(auto = value)
        }
        override fun supportsHotspot() = supported
        override suspend fun hotspot(enabled: Boolean): Int {
            events += "wifi $enabled"
            return result()
        }
        override fun show(action: String) { events += action }
    }
    private val read = settingsTools(backend).first()
    private val write = settingsTools(backend, 150).last()
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun action(name: String) = buildJsonObject { put("action", name) }
    private fun brightness(percent: String) = json("""{"action":"brightness","percent":$percent}""")

    @Test fun nextAlarmReturnsDeviceTimeOrExplicitAbsence() = runBlocking {
        assertEquals(ToolRisk.READ, read.spec.risk)
        val loaded = read.call(json("{}"), env)
        assertEquals(JsonPrimitive(next), loaded.structured!!.jsonObject["trigger_ms"])
        assertTrue("local_time" in loaded.text)
        next = null
        val none = read.call(json("{}"), env)
        assertEquals(JsonPrimitive(false), none.structured!!.jsonObject["scheduled"])
        assertFalse("local_time" in none.text)
        assertTrue(read.call(action("show_alarms"), env).isError)
    }

    @Test fun noBackgroundRequestsOrWritesWithoutGrant() = runBlocking {
        assertTrue(read.call(json("{}"), bg).isError)
        assertTrue(write.call(action("show_network"), bg).isError)
        assertTrue(write.call(brightness("10"), bg).isError)
        granted = false
        assertTrue(write.call(brightness("10"), env).isError)
        assertTrue(write.call(action("hotspot_on"), env).isError)
        assertTrue(events.isEmpty())
    }

    @Test fun panelsNeverClaimSettingsChanged() = runBlocking {
        granted = false
        for (name in listOf("show_network", "show_internet", "show_alarms", "show_timers", "show_display", "show_bluetooth")) {
            val result = write.call(action(name), env)
            assertEquals(JsonPrimitive(false), result.structured!!.jsonObject["settings_changed"])
            assertEquals(name, events.last())
        }
    }

    @Test fun rejectsUnknownActionsValuesAndExtraArguments() = runBlocking {
        for (arg in listOf("101", "0", "-5", "null", "1.5", "\"10\"", "4294967297")) {
            assertTrue(write.call(brightness(arg), env).isError)
        }
        for (args in listOf(action("brightness"), action("other"), json("""{"action":"hotspot_on","percent":5}"""))) {
            assertTrue(write.call(args, env).isError)
        }
        assertTrue(events.isEmpty())
    }

    @Test fun verifiesManualBrightnessAndAvoidsRedundantWrite() = runBlocking {
        assertEquals(ToolEffect.APPLIED, write.call(brightness("50"), env).effect)
        assertEquals(Brightness(128, false), value)
        assertEquals(ToolEffect.NONE, write.call(brightness("50"), env).effect)
        assertEquals(ToolEffect.APPLIED, write.call(action("auto_brightness"), env).effect)
        assertEquals(listOf("auto false", "level 128", "auto true"), events)
    }

    @Test fun inconsistentReadbackIsUncertain() = runBlocking {
        ignoreLevel = true
        val result = write.call(brightness("60"), env)
        assertTrue(result.isError)
        assertEquals(ToolEffect.UNKNOWN, result.effect)
    }

    @Test fun hotspotRequiresNewEnoughSystemAndHandlesCallbackFailure() = runBlocking {
        supported = false
        assertTrue(write.call(action("hotspot_on"), env).isError)
        supported = true
        assertEquals(ToolEffect.APPLIED, write.call(action("hotspot_on"), env).effect)
        result = { 14 }
        val denied = write.call(action("hotspot_off"), env)
        assertTrue(denied.isError && "14" in denied.text)
        assertEquals(ToolEffect.NONE, denied.effect)
        assertEquals(listOf("wifi true", "wifi false"), events)
    }

    @Test fun timeoutAndCancellationNeverRetryHotspot() = runBlocking {
        result = { awaitCancellation() }
        assertEquals(ToolEffect.UNKNOWN, write.call(action("hotspot_on"), env).effect)
        result = { throw CancellationException() }
        try { write.call(action("hotspot_off"), env); fail() } catch (_: CancellationException) { }
        assertEquals(2, events.size)
    }
}
