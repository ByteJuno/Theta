package io.github.bytejuno.thetacore.utility

import android.app.Application
import android.provider.AlarmClock
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.chat.deviceSettingsReview
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class DeviceSettingsReviewTest {
    @Test fun displaysPercentAndDistinctHotspotActionsAndRejectsExtraData() {
        val ui = UiStrings(RuntimeEnvironment.getApplication().resources)
        assertTrue("47%" in requireNotNull(deviceSettingsReview("""{"action":"brightness","percent":47}""", ui)))
        assertNotEquals(deviceSettingsReview("""{"action":"hotspot_on"}""", ui),
            deviceSettingsReview("""{"action":"hotspot_off"}""", ui))
        assertNull(deviceSettingsReview("""{"action":"hotspot_off","other":true}""", ui))
        assertNull(deviceSettingsReview("""{"action":"brightness","percent":0}""", ui))
    }

    @Test fun preAndroid16UsesSystemPanelsOnlyForNetworkSettings() {
        val app = RuntimeEnvironment.getApplication()
        val backend = AndroidDeviceSettings(app)
        assertFalse(backend.supportsHotspot())
        backend.show("show_alarms")
        assertEquals(AlarmClock.ACTION_SHOW_ALARMS, shadowOf(app).nextStartedActivity.action)
        backend.show("show_timers")
        assertEquals(AlarmClock.ACTION_SHOW_TIMERS, shadowOf(app).nextStartedActivity.action)
        assertThrows(IllegalArgumentException::class.java) { backend.show("arbitrary") }
    }
}
