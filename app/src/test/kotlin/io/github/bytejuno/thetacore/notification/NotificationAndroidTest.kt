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
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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

    @Test fun rejectedUpdateRemovesPreviousEntryFromToolResults() = runBlocking {
        val history = NotificationHistory({ true }, initiallyEnabled = true)
        val tool = RecentNotificationsTool(history, context::getString)
        val env = ToolEnv("run", "session", "call", true, { _, _ -> })
        suspend fun count() = tool.call(buildJsonObject {}, env).structured!!
            .jsonObject.getValue("notifications").jsonArray.size
        fun post(sbn: StatusBarNotification) = history.record(sbn.key) { extractRecentNotification(context, sbn) }

        for ((key, value) in listOf(
            Notification.EXTRA_TEXT to "验证码",
            Notification.EXTRA_TEXT to "x".repeat(16_385),
            Notification.EXTRA_TITLE to "Security code",
            Notification.EXTRA_TITLE to "x".repeat(4097),
            Notification.EXTRA_TITLE_BIG to "Verification code",
            Notification.EXTRA_TITLE_BIG to "x".repeat(4097),
            Notification.EXTRA_BIG_TEXT to "Password reset",
            Notification.EXTRA_BIG_TEXT to "x".repeat(16_385),
        )) {
            post(notification())
            assertEquals(1, count())
            post(notification {
                extras.putString(Notification.EXTRA_BIG_TEXT, "A3B7C9")
                extras.putString(key, value)
            })
            assertEquals(key, 0, count())
        }
        assertEquals("Expanded delivery update", extractRecentNotification(context, notification {
            extras.putString(Notification.EXTRA_TITLE_BIG, "Delivery details")
            extras.putString(Notification.EXTRA_BIG_TEXT, "Expanded delivery update")
        })!!.text)
    }

    @Test fun atomicPreferenceIsDefaultOffAndPersistsOnlyOneBit() {
        val directory = Files.createTempDirectory("notification-preference").toFile()
        val file = directory.resolve("notification-history-enabled")
        fun openStore(check: (NotificationPreference) -> Unit) {
            val job = SupervisorJob()
            try {
                check(NotificationPreference(directory, CoroutineScope(Dispatchers.IO + job)))
            } finally { runBlocking { job.cancelAndJoin() } }
        }
        try {
            openStore { assertFalse(it.read()); it.write(true) }
            assertArrayEquals(byteArrayOf(1), file.readBytes())
            openStore { assertTrue(it.read()); it.write(false) }
            assertArrayEquals(byteArrayOf(0), file.readBytes())
            openStore { assertFalse(it.read()) }
            file.writeText("corrupt")
            openStore { assertFalse(it.read()); it.write(true) }
            assertArrayEquals(byteArrayOf(1), file.readBytes())
            assertEquals(listOf(file.name), directory.list()!!.toList())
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

    @Test fun onlyUserDismissalsAreSearchableWithSeparateConsent() {
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        val component = ComponentName(context, ThetaNotificationListenerService::class.java)
        val history = NotificationRuntime.history(context)
        val controller = Robolectric.buildService(ThetaNotificationListenerService::class.java).create()
        val service = controller.get()
        val rankings = org.robolectric.util.ReflectionHelpers.callConstructor(NotificationListenerService.RankingMap::class.java,
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Array<NotificationListenerService.Ranking>::class.java,
                emptyArray<NotificationListenerService.Ranking>()))
        val store = io.github.bytejuno.thetacore.personal.AndroidPersonalStore(context)
        val source = io.github.bytejuno.thetacore.personal.PersonalSource.HISTORY
        fun matches() = history.recent(query = "Parcel", includeDismissed = true, now = 100L)
        fun remove(reason: Int) {
            val post = notification()
            service.onNotificationPosted(post, rankings)
            service.onNotificationRemoved(post, rankings, reason)
        }
        try {
            manager.setNotificationListenerAccessGranted(component, true)
            history.setEnabled(true)
            store.toggle(source, false)
            remove(NotificationListenerService.REASON_CANCEL)
            assertNull(matches())
            store.toggle(source, true)
            assertTrue(store.allowed(source))
            assertTrue(matches()!!.isEmpty())
            remove(NotificationListenerService.REASON_CANCEL)
            assertTrue(history.recent()!!.isEmpty())
            assertEquals(1, matches()!!.size)
            remove(NotificationListenerService.REASON_APP_CANCEL)
            assertTrue(matches()!!.isEmpty())
            remove(NotificationListenerService.REASON_CANCEL_ALL)
            assertEquals(1, matches()!!.size)
            store.toggle(source, false)
            assertNull(matches())
            assertEquals(0, history.state.value.count)
            store.toggle(source, true)
            remove(NotificationListenerService.REASON_CANCEL)
            history.clearHistory()
            assertTrue(matches()!!.isEmpty())
            remove(NotificationListenerService.REASON_CANCEL)
            manager.setNotificationListenerAccessGranted(component, false)
            assertNull(matches())
            manager.setNotificationListenerAccessGranted(component, true)
            assertTrue(matches()!!.isEmpty())
        } finally {
            store.toggle(source, false)
            history.setEnabled(false)
            controller.destroy()
        }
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
