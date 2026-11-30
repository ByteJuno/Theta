package io.github.bytejuno.thetacore.chat

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.os.PowerManager
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.automation.AUTOMATION_SESSION
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChatRunNotificationsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)

    @Test @Config(sdk = [36]) fun activeRunRequestsLiveUpdateWithStopAndShortLabel() {
        val presence = AndroidChatTaskPresence(app) {}
        for (phase in listOf(ChatTaskProgress.Model, ChatTaskProgress.Tool("calendar"))) {
            val notification = presence.notification("token", phase, true)
            assertEquals(Notification.ProgressStyle::class.java.name, notification.extras.getString(Notification.EXTRA_TEMPLATE))
            assertTrue(notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
            assertTrue(notification.extras.getBoolean("android.requestPromotedOngoing"))
            assertTrue(notification.shortCriticalText.orEmpty().length in 1..7)
            assertTrue(notification.hasPromotableCharacteristics())
            assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
            assertEquals("token", shadowOf(notification.actions.single().actionIntent).savedIntent.getStringExtra(EXECUTION_ID))
        }
        val fallback = presence.notification("token", ChatTaskProgress.Model, false)
        assertEquals(Notification.BigTextStyle::class.java.name, fallback.extras.getString(Notification.EXTRA_TEMPLATE))
        assertFalse(fallback.extras.getBoolean("android.requestPromotedOngoing"))
    }

    @Test fun postsRedactedSessionResultsAndClearsOnlyTheOpenedConversation() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        power.setIsInteractive(true)
        keyguard.setKeyguardLocked(false)
        val state = ChatState(messages = listOf(message(Role.ASSISTANT, textPart("private".repeat(100)))))
        val view = Any()
        try {
            ChatResultNotifications.viewing(app, view, "first")
            ChatResultNotifications.post(app, "first", "1", state, R.string.chat_complete, false)
            assertEquals(0, manager.activeNotifications.size)
            keyguard.setKeyguardLocked(true)
            ChatResultNotifications.post(app, "first", "1", state, R.string.chat_complete, true)
            val result = manager.activeNotifications.single().notification
            assertEquals(600, result.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)!!.length)
            assertEquals(Notification.VISIBILITY_PRIVATE, result.visibility)
            assertEquals(app.getString(R.string.chat_result_success), result.publicVersion.extras.getString(Notification.EXTRA_TITLE))
            assertNull(result.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertNull(result.publicVersion.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
            assertEquals(NotificationManager.IMPORTANCE_DEFAULT, manager.getNotificationChannel(result.channelId).importance)
            val intent = shadowOf(result.contentIntent).savedIntent
            assertEquals(MainActivity::class.java.name, intent.component!!.className)
            assertEquals("first", intent.getStringExtra(AUTOMATION_SESSION))
            keyguard.setKeyguardLocked(false)
            ChatResultNotifications.post(app, "second", "2", ChatState(), R.string.chat_paused, true)
            ChatResultNotifications.viewing(app, view, "first")
            val quiet = manager.activeNotifications.single().notification
            assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(quiet.channelId).importance)
            assertEquals(app.getString(R.string.chat_result_open), quiet.extras.getString(Notification.EXTRA_TEXT))
            assertNotEquals(result.contentIntent, quiet.contentIntent)
            assertEquals(app.getString(R.string.chat_result_paused), quiet.extras.getString(Notification.EXTRA_TITLE))
            power.setIsInteractive(false)
            ChatResultNotifications.post(app, "first", "3", state, R.string.chat_stopped, false)
            ChatResultNotifications.post(app, "first", "4", state, R.string.chat_model_failed, false)
            val titles = manager.activeNotifications.map { it.notification.extras.getString(Notification.EXTRA_TITLE) }
            assertTrue(app.getString(R.string.chat_result_stopped) in titles)
            assertTrue(app.getString(R.string.chat_result_failure) in titles)
        } finally {
            ChatResultNotifications.viewing(app, view, null)
        }
    }

    @Test fun deniedPermissionRequestsOnceAndSkipsResultDelivery() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var attempts = 0
        repeat(2) { requestChatNotificationsOnce(app) { attempts++; error("Launcher unavailable") } }
        assertEquals(1, attempts)
        ChatResultNotifications.post(app, "session", "run", ChatState(), R.string.chat_complete, false)
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test fun alreadyGrantedPermissionSkipsPrompt() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var attempts = 0
        requestChatNotificationsOnce(app) { attempts++ }
        assertEquals(0, attempts)
    }
}
