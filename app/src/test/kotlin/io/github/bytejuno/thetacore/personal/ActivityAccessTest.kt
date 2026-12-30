package io.github.bytejuno.thetacore.personal

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Process
import android.app.NotificationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowUsageStatsManager.EventBuilder

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ActivityAccessTest {
    @Test fun cachedLocationRequiresSeparateOptInAndHealthStaysUnavailableOnApi33() {
        val app = RuntimeEnvironment.getApplication()
        val store = AndroidActivityStore(app)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertTrue(ActivityKind.entries.none(store::allowed))
        store.toggle(ActivityKind.LOCATION, true)
        assertTrue(store.allowed(ActivityKind.LOCATION))
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertFalse(store.allowed(ActivityKind.LOCATION))
        store.toggle(ActivityKind.STEPS, true)
        assertFalse(store.allowed(ActivityKind.STEPS))
    }

    @Test fun systemEventsRespectTheSelectedPackageAndSeparateSourceSwitches() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val store = AndroidActivityStore(app)
        val ops = shadowOf(requireNotNull(app.getSystemService(AppOpsManager::class.java)))
        fun grant(mode: Int) = ops.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName, mode)
        grant(AppOpsManager.MODE_ALLOWED)
        store.toggle(ActivityKind.RECENT, true)
        assertTrue(store.allowed(ActivityKind.RECENT))
        assertFalse(store.allowed(ActivityKind.USAGE))
        val events = shadowOf(requireNotNull(app.getSystemService(UsageStatsManager::class.java)))
        fun event(pkg: String, time: Long, type: Int = UsageEvents.Event.ACTIVITY_RESUMED) {
            events.addEvent(EventBuilder.buildEvent().setPackage(pkg).setClass("PrivateActivity")
                .setTimeStamp(time).setEventType(type).build())
        }
        event("org.app", 100L)
        event("org.app", 220L, UsageEvents.Event.ACTIVITY_PAUSED)
        event("org.app", 240L)
        event("org.app", 260L)
        event("org.app.beta", 270L)
        val query = ActivityQuery(ActivityKind.RECENT, 1, 3, "org.app", includeRepeats = true)
        val rows = store.read(query, 200L, 300L).getValue("apps").jsonArray
        assertEquals(listOf(260L, 240L), rows.map { it.jsonObject.getValue("resumed_ms").jsonPrimitive.long })
        store.toggle(ActivityKind.USAGE, true)
        val duration = ActivityQuery(ActivityKind.USAGE, 1, 3, "org.app")
        val row = store.read(duration, 200L, 300L).getValue("apps").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(80L), row["foreground_ms"])
        grant(AppOpsManager.MODE_IGNORED)
        assertFalse(store.allowed(ActivityKind.RECENT))
        assertFalse(store.allowed(ActivityKind.USAGE))
    }

    @Test fun environmentUsesItsOwnSwitchAndNoHistory() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val store = AndroidActivityStore(app)
        val raw = """{"kind":"environment"}"""
        val q = ActivityQuery.parse(Json.parseToJsonElement(raw).jsonObject)
        assertNull(q.kind.permission())
        assertFalse(store.allowed(q.kind))
        store.toggle(q.kind, true)
        assertEquals(listOf(q.kind), ActivityKind.entries.filter(store::allowed))
        val result = store.read(q, 0, 0)
        assertEquals(JsonPrimitive("android_environment"), result["source"])
        val review = activityReview(raw, UiStrings(app.resources))
        assertFalse(review.contains("{") || review.contains("24"))
        assertTrue(review.isNotBlank())
        store.toggle(q.kind, false)
        assertFalse(store.allowed(q.kind))
    }

    @Test fun categoriesDoNotDiscloseDeviceIdentifiersOrAssumeRoutes() {
        val result = environmentReport(false, true, AudioManager.RINGER_MODE_VIBRATE,
            NotificationManager.INTERRUPTION_FILTER_PRIORITY, listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, 2147483647), 3, 2)
        assertEquals(JsonPrimitive(false), result["interactive"])
        assertEquals(JsonPrimitive(true), result["device_locked"])
        assertEquals(JsonPrimitive("priority"), result["dnd_filter"])
        assertEquals(JsonPrimitive("vibrate"), result["ringer_mode"])
        assertEquals(JsonPrimitive(2), result["secondary_display_count"])
        assertEquals(listOf("bluetooth", "other", "speaker"), result.getValue("available_audio_outputs")
            .jsonArray.map { it.jsonPrimitive.content })
        val missing = environmentReport(null, null, -1, NotificationManager.INTERRUPTION_FILTER_UNKNOWN, null, null, null)
        assertEquals(setOf("available", "source"), missing.keys)
        assertEquals(JsonPrimitive(false), missing["available"])
    }

    @Test fun reviewShowsExactPackageAndExplainsRepeatedEventsOnlyWhenRequested() {
        val strings = UiStrings(RuntimeEnvironment.getApplication().resources)
        val timeline = activityReview(
            """{"kind":"recent_apps","package_name":"org.Example","include_repeats":true,"limit":7}""", strings,
        )
        assertTrue(timeline.contains(strings.get(R.string.activity_package_only, "org.Example")))
        assertTrue(timeline.contains(strings.get(R.string.activity_event_limit, 7)))
        assertFalse(timeline.contains(strings.get(R.string.activity_limit, 7)))
        val usage = activityReview("""{"kind":"app_usage","package_name":"org.Example","limit":7}""", strings)
        assertTrue(usage.contains(strings.get(R.string.activity_package_only, "org.Example")))
        assertFalse(usage.contains(strings.get(R.string.activity_event_limit, 7)))
        assertFalse(usage.contains(strings.get(R.string.activity_limit, 7)))
    }

    @Test fun reviewIncludesRangeAndLimitOnlyForUsage() {
        val strings = UiStrings(RuntimeEnvironment.getApplication().resources)
        val review = activityReview("""{"kind":"recent_apps","limit":3,"hours":17}""", strings)
        assertTrue(review.contains("17") && review.contains("3") && !review.contains("{"))
        val health = activityReview("""{"kind":"weight"}""", strings)
        assertTrue(health.contains("24") && !health.contains("10"))
    }
}
