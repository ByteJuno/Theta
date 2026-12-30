package io.github.bytejuno.thetacore.utility

import android.app.AppOpsManager
import android.app.Application
import android.os.Process
import android.provider.AlarmClock
import android.provider.Settings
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

    @Test fun timeoutReviewUsesSameSecondBoundsAndKeysAsExecution() {
        val ui = UiStrings(RuntimeEnvironment.getApplication().resources)
        assertTrue("120" in requireNotNull(deviceSettingsReview("""{"action":"screen_timeout","seconds":120}""", ui)))
        assertNull(deviceSettingsReview("""{"action":"screen_timeout","seconds":1801}""", ui))
        assertNull(deviceSettingsReview("""{"action":"screen_timeout","seconds":"90"}""", ui))
        assertNull(deviceSettingsReview("""{"action":"screen_timeout","seconds":120,"other":true}""", ui))
    }

    @Test fun systemTimeoutUsesMillisecondsAndRechecksPermission() {
        val app = RuntimeEnvironment.getApplication()
        val backend = AndroidDeviceSettings(app)
        val ops = shadowOf(checkNotNull(app.getSystemService(AppOpsManager::class.java)))
        fun setWriteMode(mode: Int) {
            ops.setMode(AppOpsManager.OPSTR_WRITE_SETTINGS, Process.myUid(), app.packageName, mode)
        }
        setWriteMode(AppOpsManager.MODE_ALLOWED)
        try {
            backend.setScreenTimeout(120)
            assertEquals(120_000L, Settings.System.getLong(app.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT))
            assertEquals(120_000L, backend.screenTimeoutMs())
            assertThrows(IllegalArgumentException::class.java) { backend.setScreenTimeout(0) }
        } finally {
            setWriteMode(AppOpsManager.MODE_IGNORED)
        }
        assertThrows(IllegalStateException::class.java) { backend.setScreenTimeout(60) }
        assertEquals(120_000L, backend.screenTimeoutMs())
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
