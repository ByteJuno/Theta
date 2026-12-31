package io.github.bytejuno.thetacore.chat

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import io.github.bytejuno.thetacore.overlay.ControlNotice
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
import io.github.bytejuno.thetacore.overlay.ControlTarget
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.os.PowerManager
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.automation.AUTOMATION_SESSION
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChatRunNotificationsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)

    @Test @Config(sdk = [36]) fun liveMascotFollowsTaskPhaseWithoutChangingTheOpenAction() {
        val presence = AndroidChatTaskPresence(app) {}
        val model = presence.notification("token", ChatTaskProgress.Model, promote = true)
        val tool = presence.notification("token", ChatTaskProgress.Tool("clock"), promote = true)
        assertEquals(R.drawable.ic_theta_thinking, requireNotNull(model.smallIcon).resId)
        assertEquals(R.drawable.ic_theta_working, requireNotNull(tool.smallIcon).resId)
        assertEquals(model.contentIntent, tool.contentIntent)
        for (icon in listOf(R.drawable.ic_theta_thinking, R.drawable.ic_theta_working,
            R.drawable.ic_theta_waiting, R.drawable.ic_theta_done)) {
            assertNotNull(app.getDrawable(icon))
        }
    }

    @Test @Config(sdk = [36]) fun activeRunRequestsStreamlinedLiveUpdateAndKeepsFallbackActions() {
        val presence = AndroidChatTaskPresence(app) {}
        val startedAt = 1_700_000_000_000L
        val expectedPromotedTitles = mapOf(
            ChatTaskProgress.Model to app.getString(R.string.chat_task_title_model),
            ChatTaskProgress.Tool("host_screen_tap", "host/screen_tap") to app.getString(R.string.chat_builtin_screen_tap),
            ChatTaskProgress.Tool("host_screen_tap_979df1570ec1", "host/screen_tap") to app.getString(R.string.chat_builtin_screen_tap),
            ChatTaskProgress.Tool("host_screen_tap") to "host_screen_tap",
            ChatTaskProgress.Tool("calendar") to "calendar",
        )
        for ((phase, title) in expectedPromotedTitles) {
            val notification = presence.notification("token", phase, promote = true, startedAtEpochMs = startedAt)
            // Promoted Live Update card omits BigTextStyle, Chronometer, and action buttons.
            assertNull(notification.extras.getString(Notification.EXTRA_TEMPLATE))
            assertEquals(title, notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            assertFalse(notification.extras.getCharSequence(Notification.EXTRA_TEXT).isNullOrBlank())
            assertFalse(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
            assertFalse(notification.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
            assertTrue(notification.extras.getBoolean("android.requestPromotedOngoing"))
            assertTrue(notification.shortCriticalText.orEmpty().length in 1..7)
            assertTrue(notification.hasPromotableCharacteristics())
            assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
            assertNotNull(notification.publicVersion)
            assertTrue(notification.actions.isNullOrEmpty())
        }
        // Single-task meta title displays model name; multi-task displays plural count; intent targets session.
        val singleWithMeta = presence.notification(
            "token",
            ChatTaskProgress.Model,
            promote = true,
            meta = ChatTaskRunMeta(sessionId = "sess-42", title = "GPT-5"),
            runningCount = 1,
        )
        assertEquals("GPT-5", singleWithMeta.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals("sess-42", shadowOf(singleWithMeta.contentIntent).savedIntent.getStringExtra(AUTOMATION_SESSION))
        val multi = presence.notification("token", ChatTaskProgress.Model, promote = true, runningCount = 3)
        assertEquals(
            app.getString(R.string.chat_live_update_running_count, 3),
            multi.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )

        val fallback = presence.notification("token", ChatTaskProgress.Model, promote = false, startedAtEpochMs = startedAt)
        assertEquals(Notification.BigTextStyle::class.java.name, fallback.extras.getString(Notification.EXTRA_TEMPLATE))
        assertFalse(fallback.extras.getBoolean("android.requestPromotedOngoing"))
        assertNull(fallback.shortCriticalText)
        assertEquals(
            listOf(app.getString(R.string.chat_task_action_open), app.getString(R.string.floating_progress_supplement),
                app.getString(R.string.chat_stop)),
            fallback.actions.map { it.title.toString() },
        )
        assertEquals("token", shadowOf(fallback.actions.last().actionIntent).savedIntent.getStringExtra(EXECUTION_ID))

        // The app already shows task progress while visible.
        presence.setSuppressLiveUpdate(true)
        val suppressed = presence.notification("token", ChatTaskProgress.Tool("host_screen_tap", "host/screen_tap"), promote = true, startedAtEpochMs = startedAt)
        assertFalse(suppressed.extras.getBoolean("android.requestPromotedOngoing"))
        assertNull(suppressed.shortCriticalText)
        assertEquals(app.getString(R.string.chat_builtin_screen_tap), suppressed.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(app.getString(R.string.chat_stop), suppressed.actions.last().title.toString())
        presence.setSuppressLiveUpdate(false)
        val resumed = presence.notification("token", ChatTaskProgress.Model, promote = true, startedAtEpochMs = startedAt)
        assertTrue(resumed.extras.getBoolean("android.requestPromotedOngoing"))
    }

    @Test @Config(sdk = [36]) fun screenRoutesPromoteOnlyInBackgroundWithoutAnOwnedWindow() {
        val presence = AndroidChatTaskPresence(app) {}
        for (target in ControlTarget.entries) {
            presence.setSuppressLiveUpdate(true)
            presence.setScreenControl(ControlNotice("exec", target, false))
            val foreground = presence.notification("exec", ChatTaskProgress.Model, true)
            assertEquals(app.getString(target.label), foreground.extras.getString(Notification.EXTRA_TITLE))
            assertNull(foreground.shortCriticalText)
            assertFalse(foreground.extras.getBoolean("android.requestPromotedOngoing"))
            assertNull(presence.notification("other", ChatTaskProgress.Model, true).shortCriticalText)
            presence.setSuppressLiveUpdate(false)
            val live = presence.notification("exec", ChatTaskProgress.Model, true,
                meta = ChatTaskRunMeta("session", "model"), runningCount = 2)
            assertEquals(app.getString(target.label), live.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(app.getString(target.shortLabel), live.shortCriticalText)
            assertTrue(live.extras.getBoolean("android.requestPromotedOngoing"))
            assertTrue(live.hasPromotableCharacteristics())
            presence.setScreenControl(ControlNotice("exec", target, true))
            val plain = presence.notification("exec", ChatTaskProgress.Tool("host_screen_tap", "host/screen_tap"), true)
            assertNull(plain.shortCriticalText)
            assertEquals(app.getString(target.label), plain.extras.getString(Notification.EXTRA_TITLE))
            assertEquals("exec", shadowOf(plain.actions.last().actionIntent).savedIntent.getStringExtra(EXECUTION_ID))
        }
        presence.setSuppressLiveUpdate(true)
        presence.setScreenControl(null)
        assertNull(presence.notification("exec", ChatTaskProgress.Model, true).shortCriticalText)
        presence.setSuppressLiveUpdate(false)
        assertNotNull(presence.notification("exec", ChatTaskProgress.Model, true).shortCriticalText)
    }

    @Test @Config(sdk = [36]) fun pausedStatusIsScopedToOwnerAndClearsOnResume() {
        val presence = AndroidChatTaskPresence(app) {}
        val current = ControlNotice("exec", ControlTarget.MAIN, false, ScreenPause.PAUSED)
        presence.setScreenControl(current)
        val notification = presence.notification("exec", ChatTaskProgress.Model, true)
        assertEquals(app.getString(R.string.main_screen_paused), notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(app.getString(R.string.main_screen_paused_short), notification.shortCriticalText)
        assertEquals(app.getString(R.string.main_screen_pause_notice), notification.extras.getString(Notification.EXTRA_TEXT))
        assertNotEquals(notification.shortCriticalText, presence.notification("other", ChatTaskProgress.Model, true).shortCriticalText)
        presence.setScreenControl(current.copy(pause = null))
        assertEquals(app.getString(R.string.control_main_short), presence.notification("exec", ChatTaskProgress.Model, true).shortCriticalText)
    }

    @Test @Config(sdk = [36]) fun monitorCanPromotePrivatelyAndOpensOnlyItsOwningSession() {
        val presence = AndroidChatTaskPresence(app) {}
        val wait = ChatTaskProgress.BackgroundWait("private watch label")
        val meta = ChatTaskRunMeta("watch-session")
        val live = presence.notification("watch", wait, true, meta = meta)
        assertTrue(live.extras.getBoolean("android.requestPromotedOngoing"))
        assertTrue(live.hasPromotableCharacteristics())
        assertEquals(app.getString(R.string.chat_capsule_monitor), live.shortCriticalText)
        assertEquals(app.getString(R.string.chat_wakeup_codex_watching), live.extras.getString(Notification.EXTRA_TITLE))
        assertFalse(live.extras.getString(Notification.EXTRA_TEXT).orEmpty().contains(wait.label))
        assertTrue(live.actions.isNullOrEmpty())
        assertEquals("watch-session", shadowOf(live.contentIntent).savedIntent.getStringExtra(AUTOMATION_SESSION))
        presence.setSuppressLiveUpdate(true)
        val plain = presence.notification("watch", wait, true, meta = meta)
        assertNull(plain.shortCriticalText)
        assertEquals(app.getString(R.string.chat_task_action_open), plain.actions.single().title.toString())
        assertEquals(live.contentIntent, plain.contentIntent)
    }

    @Test @Config(sdk = [36]) fun backgroundBatchUsesPrivateStatusAndReturnsToParent() {
        val presence = AndroidChatTaskPresence(app) {}
        val token = delegationPresenceId()
        for (promoted in listOf(true, false)) {
            val notice = presence.notification(token, ChatTaskProgress.BackgroundWait("private prompt"), promoted,
                meta = ChatTaskRunMeta("parent"))
            assertEquals(app.getString(R.string.chat_background_delegation), notice.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(app.getString(R.string.chat_background_delegation), notice.extras.getString(Notification.EXTRA_TEXT))
            assertEquals("parent", shadowOf(notice.contentIntent).savedIntent.getStringExtra(AUTOMATION_SESSION))
            if (promoted) assertEquals(app.getString(R.string.chat_capsule_delegation), notice.shortCriticalText)
            else assertEquals(app.getString(R.string.chat_task_action_open), notice.actions.single().title.toString())
        }
    }

    @Test @Config(sdk = [36]) fun collidingSessionsNeverRetargetAnEarlierMonitorClick() {
        val presence = AndroidChatTaskPresence(app) {}
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val watch = presence.notification("watch", ChatTaskProgress.BackgroundWait("private"), true,
            meta = ChatTaskRunMeta("Aa"))
        val run = presence.notification("run", ChatTaskProgress.Model, false, meta = ChatTaskRunMeta("BB"))
        assertNotEquals(watch.contentIntent, run.contentIntent)
        assertEquals(run.contentIntent, run.actions.first().actionIntent)
        for ((notice, session) in listOf(watch to "Aa", run to "BB")) {
            val intent = shadowOf(notice.contentIntent).savedIntent
            assertEquals(MainActivity::class.java.name, intent.component?.className)
            assertEquals(QuickEntryContract.ACTION_FULL_CHAT, intent.action)
            assertEquals(session, intent.getStringExtra(AUTOMATION_SESSION))
        }
    }

    @Test fun waitingOwnerSurvivesPhaseChangesAndUnrelatedCleanup() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val presence = AndroidChatTaskPresence(app) {}
        fun owner() = shadowOf(manager.activeNotifications.single().notification.contentIntent)
            .savedIntent.getStringExtra(AUTOMATION_SESSION)
        presence.update("one", ChatTaskProgress.Approval, ChatTaskRunMeta("Aa"))
        presence.update("two", ChatTaskProgress.Recovery, ChatTaskRunMeta("BB"))
        assertEquals("BB", owner())
        presence.finish("two", null)
        assertEquals("Aa", owner())
        presence.update("one", ChatTaskProgress.Recovery)
        presence.finish("one", ChatTaskProgress.Recovery)
        presence.finish("two", null)
        assertEquals("Aa", owner())
        presence.finish("one", null)
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test fun onlyFullyPausedWorkReleasesItsWakeLockAndOtherRunsStayActive() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val service = Robolectric.buildService(ChatTaskService::class.java).create().get()
        lateinit var presence: AndroidChatTaskPresence
        val host = object : ContextWrapper(app) {
            override fun startForegroundService(intent: Intent): ComponentName {
                check(presence.attach(service, intent.getStringExtra(EXECUTION_ID)))
                return checkNotNull(intent.component)
            }
        }
        presence = AndroidChatTaskPresence(host) {}
        val paused = ControlNotice("owner", ControlTarget.MAIN, true, ScreenPause.PAUSED)
        presence.update("owner", ChatTaskProgress.Model)
        presence.setScreenControl(paused.copy(pause = ScreenPause.PAUSING))
        assertTrue(service.keepAwake)
        presence.setScreenControl(paused)
        assertFalse(service.keepAwake)
        presence.update("other", ChatTaskProgress.Model)
        assertTrue(service.keepAwake)
        presence.finish("other", null)
        assertFalse(service.keepAwake)
        presence.setScreenControl(paused.copy(pause = null))
        assertTrue(service.keepAwake)
        presence.finish("owner", null)
    }

    @Test fun failedSwitchRestoresExistingMonitorWithoutAnotherServiceStart() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val foreground = Robolectric.buildService(ChatTaskService::class.java).create().get()
        lateinit var presence: AndroidChatTaskPresence
        var starts = 0
        val host = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName {
                starts++
                check(presence.attach(foreground, service.getStringExtra(EXECUTION_ID)))
                return checkNotNull(service.component)
            }
        }
        var shown: String? = null
        presence = AndroidChatTaskPresence(host) { task ->
            shown = task?.taskId
            if (shown == "run") error("output unavailable")
        }
        presence.update("watch", ChatTaskProgress.BackgroundWait("label", alarmOnly = true), ChatTaskRunMeta("Aa"))
        val failure = runCatching { presence.update("run", ChatTaskProgress.Model, ChatTaskRunMeta("BB")) }.exceptionOrNull()
        assertTrue(failure is ChatTaskPresenceException)
        assertEquals(1, starts)
        assertEquals("watch", shown)
        assertFalse(foreground.keepAwake)
        val notice = manager.activeNotifications.single().notification
        assertEquals("Aa", shadowOf(notice.contentIntent).savedIntent.getStringExtra(AUTOMATION_SESSION))
        assertEquals(1, notice.actions.size)
        presence.finish("watch", null)
        assertNull(shown)
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test fun monitorsYieldToRunsAndReturnWhenTheLastExecutionEnds() {
        val tasks = linkedMapOf<String, ChatTaskProgress>("run" to ChatTaskProgress.Model,
            "watch" to ChatTaskProgress.BackgroundWait("one"), "second" to ChatTaskProgress.BackgroundWait("two"))
        fun pick(control: String? = null) = selectPresenceId(tasks, control, "second", "watch") {
            it is ChatTaskProgress.BackgroundWait
        }
        assertEquals("run", pick())
        tasks["tool"] = ChatTaskProgress.Tool("read")
        assertEquals("run", pick("run"))
        assertEquals("tool", pick())
        tasks.remove("run"); tasks.remove("tool")
        assertEquals("second", pick())
        tasks.remove("second")
        assertEquals("watch", pick())
        tasks.clear()
        assertNull(pick())
    }

    @Test fun supplementTargetsOnlyItsOriginalActiveExecution() {
        val action = chatTaskSupplementAction(app, "current")
        val intent = shadowOf(action.actionIntent).savedIntent
        assertEquals(ChatTaskSupplementReceiver::class.java.name, intent.component?.className)
        val input = requireNotNull(action.remoteInputs).single()
        val state = ChatState(sessionId = "s", loading = false, active = true, executionId = "current")
        assertNull(taskSupplement(intent, state))
        android.app.RemoteInput.addResultsToIntent(arrayOf(input), intent, android.os.Bundle().apply {
            putCharSequence(input.resultKey, "  more  ")
        })
        assertEquals("more", taskSupplement(intent, state))
        assertNull(taskSupplement(intent, state.copy(executionId = "next")))
        assertNull(taskSupplement(intent, state.copy(active = false)))
        assertNull(taskSupplement(intent, state.copy(pending = true)))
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
