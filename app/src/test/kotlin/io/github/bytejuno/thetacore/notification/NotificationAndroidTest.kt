package io.github.bytejuno.thetacore.notification

import android.app.Application
import android.app.Notification
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.app.NotificationManager
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.provider.Settings
import android.service.notification.StatusBarNotification
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class NotificationAndroidTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun notification(pkg: String = "com.delivery", edit: Notification.() -> Unit = {}): StatusBarNotification {
        val n = Notification.Builder(context, "delivery").setContentTitle("Parcel update")
            .setContentText("Arriving today").build().apply(edit)
        return StatusBarNotification(pkg, pkg, 1, "delivery", 1000, 0, 0, n, android.os.Process.myUserHandle(), 99L)
    }

    @Test fun excludesSelfOngoingForegroundMediaSecretSensitiveAndMalformedEntries() {
        assertEquals("Arriving today", extractRecentNotification(context, notification())!!.text)
        assertNull(extractRecentNotification(context, notification(context.packageName)))
        for (flags in listOf(Notification.FLAG_ONGOING_EVENT, Notification.FLAG_FOREGROUND_SERVICE))
            assertNull(extractRecentNotification(context, notification { this.flags = flags }))
        assertNull(extractRecentNotification(context, notification { visibility = Notification.VISIBILITY_SECRET }))
        assertNull(extractRecentNotification(context, notification { category = Notification.CATEGORY_TRANSPORT }))
        assertNull(extractRecentNotification(context, notification { extras.putString(Notification.EXTRA_MEDIA_SESSION, "media") }))
        for (key in listOf("android.sensitive", "android.isSensitive", "android.redacted")) {
            assertNull(extractRecentNotification(context, notification { extras.putBoolean(key, true) }))
        }
        for (text in listOf("OTP 123456", "验证码：836592", "Verification code", "Your code is 1234", "Content hidden")) {
            assertNull(text, extractRecentNotification(context, notification { extras.putString(Notification.EXTRA_TEXT, text) }))
        }
        assertNull(extractRecentNotification(context, notification { extras.putString(Notification.EXTRA_BIG_TEXT, "x".repeat(16_385)) }))
        assertNull(extractRecentNotification(context, notification { extras.putString(Notification.EXTRA_BIG_TEXT, "Password reset") }))
        assertNotNull(extractRecentNotification(context, notification { extras.putBoolean("android.sensitive", false) }))
    }

    @Test fun atomicPreferenceIsDefaultOffAndPersistsOnlyOneBit() {
        val directory = Files.createTempDirectory("notification-preference").toFile()
        try {
            val preference = NotificationPreference(directory)
            assertFalse(preference.read()); preference.write(true)
            assertTrue(NotificationPreference(directory).read())
            assertArrayEquals(byteArrayOf(1), directory.resolve("notification-history-enabled").readBytes())
            preference.write(false); assertFalse(NotificationPreference(directory).read())
            directory.resolve("notification-history-enabled").writeText("corrupt")
            assertFalse(NotificationPreference(directory).read())
            assertEquals(listOf("notification-history-enabled"), directory.list()!!.toList())
        } finally { directory.deleteRecursively() }
    }

    @Test fun listenerCallbacksUseTheSameDoubleGateAndWipeOnDisconnectOrPermissionLoss() {
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        val component = ComponentName(context, ThetaNotificationListenerService::class.java)
        val history = NotificationRuntime.history(context)
        val controller = Robolectric.buildService(ThetaNotificationListenerService::class.java).create()
        val service = controller.get()
        val rankings = org.robolectric.util.ReflectionHelpers.callConstructor(NotificationListenerService.RankingMap::class.java,
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Array<NotificationListenerService.Ranking>::class.java, emptyArray<NotificationListenerService.Ranking>()))
        try {
            history.setEnabled(false)
            manager.setNotificationListenerAccessGranted(component, true)
            service.onListenerConnected()
            service.onNotificationPosted(notification(), rankings)
            assertNull(history.recent())
            history.setEnabled(true)
            assertTrue(history.recent()!!.isEmpty())
            service.onNotificationPosted(notification(), rankings)
            assertEquals(1, history.recent()!!.size)
            service.onNotificationPosted(notification { visibility = Notification.VISIBILITY_SECRET }, rankings)
            assertTrue(history.recent()!!.isEmpty())
            service.onNotificationPosted(notification(), rankings)
            service.onListenerDisconnected()
            assertTrue(history.recent()!!.isEmpty())
            service.onNotificationPosted(notification(), rankings)
            manager.setNotificationListenerAccessGranted(component, false)
            assertNull(history.recent())
            manager.setNotificationListenerAccessGranted(component, true)
            assertTrue(history.recent()!!.isEmpty())
        } finally { history.setEnabled(false); controller.destroy() }
    }

    @Test fun settingsHandlesMissingAndDeniedActivitiesWithoutAutomaticPrompt() {
        val calls = mutableListOf<Intent>()
        var rejectAll = false
        val wrapped = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                calls += intent
                if (rejectAll) throw SecurityException()
                if (intent.action == Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) throw ActivityNotFoundException()
            }
        }
        NotificationRuntime.history(wrapped).refresh()
        assertTrue(calls.isEmpty())
        assertTrue(openNotificationAccessSettings(wrapped))
        assertEquals(listOf(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, Settings.ACTION_SETTINGS), calls.map { it.action })
        assertTrue(calls.all { it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0 })
        rejectAll = true
        assertFalse(openNotificationAccessSettings(wrapped))
    }
}
