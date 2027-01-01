package io.github.bytejuno.thetacore.entry

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.semantics.*
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiProviderSettings
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.agent.provider.openai.NoAuthCredentials
import io.github.bytejuno.thetacore.agent.protocol.ModelProvider
import io.github.bytejuno.thetacore.agent.protocol.ModelEvent
import io.github.bytejuno.thetacore.agent.protocol.ChatRequest
import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.protocol.ModelExecutionMode
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.sdk.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplication
import org.robolectric.annotation.LooperMode

/** Replace only process bootstrap; Activities, Compose, drafts, ledger and SQLite stay real. */
@Implements(ThetaApplication::class)
class QuickEntryTestApplication : ShadowApplication() {
    @Implementation fun onCreate() { }
}

/** Leave binding pending to exercise the real parser connection deadline. */
@Implements(className = "android.app.ContextImpl", isInAndroidSdk = false)
class PendingShareBinding : org.robolectric.shadows.ShadowContextImpl() {
    @Implementation override fun bindService(intent: Intent, connection: android.content.ServiceConnection, flags: Int): Boolean = true
    @Implementation override fun unbindService(connection: android.content.ServiceConnection) { }
}

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(application = ThetaApplication::class, shadows = [QuickEntryTestApplication::class], sdk = [33],
    qualifiers = "en-w400dp-h800dp-mdpi")
class QuickEntryActivityTest {
    // Queue IO completions on the test UI dispatcher; v1 can recompose on an IO worker.
    @get:Rule val compose = createEmptyComposeRule()
    private var renderedView: View? = null
    private fun pump() {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        if (renderedView != null) compose.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
        renderedView?.let { view ->
            view.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 400, 800)
        }
    }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition() && System.nanoTime() < deadline) { pump(); Thread.sleep(5) }
        assertTrue("Condition must complete within five seconds", condition())
    }
    private lateinit var host: ThetaApplication
    private lateinit var store: AndroidAgentStore
    private lateinit var owner: ChatSessionOwner
    private var budget = PluginExecutionBudget()
    private lateinit var service: HostToolExecutionService
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var session: String
    private var captureReply: (suspend () -> ScreenReply)? = null
    private var holdModel = false

    @Before fun prepare() = runBlocking {
        host = RuntimeEnvironment.getApplication() as ThetaApplication
        store = AndroidAgentStore.open(host.noBackupFilesDir, BundledSQLiteDriver())
        val backend = object : ScreenControlBackend {
            override val ready get() = captureReply != null
            override suspend fun execute(action: ScreenAction): ScreenReply = captureReply?.invoke() ?: error("Unavailable")
        }
        service = HostToolBridgeRoot(budget).initialize(screenTools = listOf(
            ScreenTool("screen_capture", ScreenController(backend, backend, { "unavailable" })))) { store }
        owner = ChatSessionOwner(scope, { service }, {
            check(holdModel) { "Must not invoke a model" }
            OpenAiRunSnapshot(OpenAiProviderSettings("chat", "https://example.invalid/v1", "model"), NoAuthCredentials)
        }, targetForRun = { ModelTarget("chat", object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = kotlinx.coroutines.flow.flow<ModelEvent> { awaitCancellation() }
        }, NoAuthCredentials) })
        owner.open().join()
        session = requireNotNull(owner.state.value.sessionId)
        fun field(name: String, value: Any) {
            ThetaApplication::class.java.getDeclaredField(name).apply { isAccessible = true }.set(host, value)
        }
        field("chat\$delegate", lazy { owner })
        field("hostToolsStartup", CompletableDeferred(service))
        field("crashRecovery", PluginCrashRecovery(FilePluginRecoveryStorage(File(host.noBackupFilesDir, "recovery-test")),
            object : PluginRecoveryClock { override fun wallMillis() = 1_000L; override fun elapsedMillis() = 1_000L }, pid = 42))
        Unit
    }

    @After fun close() {
        val job = scope.coroutineContext[Job]!!
        job.cancel()
        await { job.isCompleted }
        budget.close(); store.close()
    }

    @Test fun quickAssistantHandsOffAnOrdinaryTaskBeforeStopAndRetractsOnReturn() {
        holdModel = true
        val runtime = host.floatingProgress
        runtime.install()
        val changes = mutableListOf<Boolean>()
        runtime.observeForeground { changes += it }
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java,
            QuickEntryContract.shortcutIntent(host)).setup().visible()
        try {
            val quick = controller.get()
            val instrumentation = android.app.Instrumentation()
            await { quick.assistantId != null }
            changes.clear()
            instrumentation.callActivityOnUserLeaving(quick)
            assertTrue(changes.isEmpty())
            runBlocking { owner.send("working").join() }
            await { owner.state.value.active }
            pump()
            instrumentation.callActivityOnUserLeaving(quick)
            instrumentation.callActivityOnUserLeaving(quick)
            assertEquals(listOf(false), changes)
            controller.pause().resume()
            assertEquals(listOf(false, true), changes)
            instrumentation.callActivityOnUserLeaving(quick)
            assertEquals(listOf(false, true, false), changes)
            controller.pause().stop()
            assertFalse(changes.last())
        } finally {
            controller.destroy()
            runBlocking { owner.stop().join() }
            await { !owner.state.value.active }
        }
    }

    @Test fun expansionAndAttachmentPickersSkipTheEarlyHomeSignal() {
        val quick = Robolectric.buildActivity(QuickAskActivity::class.java,
            QuickEntryContract.shortcutIntent(host)).setup()
        try {
            for (pending in listOf(false, true)) {
                val full = fullChatIntent(quick.get(), pending)
                assertNotEquals(0, full.flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                assertEquals(pending, full.getBooleanExtra(QuickEntryContract.PENDING_SHARE, false))
            }
            fun <I, O> checkPicker(contract: androidx.activity.result.contract.ActivityResultContract<I, O>, input: I) {
                val original = contract.createIntent(host, input)
                val picker = contract.composerPicker()
                val actual = picker.createIntent(host, input)
                assertTrue(original.filterEquals(actual))
                assertEquals(original.flags or Intent.FLAG_ACTIVITY_NO_USER_ACTION, actual.flags)
                assertEquals(contract.parseResult(android.app.Activity.RESULT_CANCELED, null),
                    picker.parseResult(android.app.Activity.RESULT_CANCELED, null))
            }
            checkPicker(ActivityResultContracts.OpenDocument(), arrayOf("text/plain"))
            checkPicker(ActivityResultContracts.TakePicturePreview(), null)
            checkPicker(ActivityResultContracts.PickMultipleVisualMedia(3),
                androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            val uri = android.net.Uri.parse("content://fixture/selection")
            assertEquals(uri, ActivityResultContracts.OpenDocument().composerPicker()
                .parseResult(android.app.Activity.RESULT_OK, Intent().setData(uri)))
        } finally { quick.pause().stop().destroy() }
    }

    @Test fun floatingNewChatDoesNotReopenTheCurrentProjectOrSaveAnEmptyConversation() {
        runBlocking {
            owner.sessions.createGroup("Work").join()
            owner.sessions.selectGroup(SessionGroupFilter.Group(owner.state.value.groups.single().id)).join()
            owner.newSession().join()
        }
        val work = requireNotNull(owner.state.value.sessionId)
        assertNotNull(store.sessionPreview(work).groupId)
        owner.composerDrafts[work].edit("project only")
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        val ball = host.quickFloatingBall
        ball.install()
        try {
            ball.setEnabled(true)
            pump()
            (ball.view as android.widget.LinearLayout).getChildAt(0).performLongClick()
            val menu = requireNotNull(ball.wheel)
            val action = io.github.bytejuno.thetacore.overlay.BallCommand.NEW
            menu.getChildAt(menu.commands.indexOf(action) * 2).performClick()
            val intent = requireNotNull(shadowOf(host).nextStartedActivity)
            ball.dismissPanel()
            val window = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
            renderedView = window.get().window.decorView
            try {
                await { owner.state.value.sessionId != null && owner.state.value.sessionId != work }
                val fresh = requireNotNull(owner.state.value.sessionId)
                assertTrue(store.sessionMetadata.isQuickDraft(fresh))
                assertNull(store.sessionPreview(fresh).groupId)
                assertEquals("", owner.composerDrafts[fresh].input)
                assertEquals("project only", owner.composerDrafts[work].input)
                assertFalse(store.sessionMetadata.hasSession(fresh))
                assertTrue(store.sessionIds().isEmpty())
            } finally { window.pause().stop().destroy() }
        } finally { ball.destroy() }
    }

    @Test fun manualShortcutUsesATranslucentFullScreenHostAndLetsTheKeyboardResizeIt() {
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java, QuickEntryContract.shortcutIntent(host)).setup()
        try {
            val activity = controller.get()
            val params = activity.window.attributes
            assertFalse(activity.window.isFloating)
            assertEquals(android.view.WindowManager.LayoutParams.MATCH_PARENT, params.width)
            assertEquals(android.view.WindowManager.LayoutParams.MATCH_PARENT, params.height)
            assertEquals(0, params.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val theme = activity.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
            try { assertTrue(theme.getBoolean(0, false)) } finally { theme.recycle() }
            assertEquals(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
                params.softInputMode and android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
            assertEquals(0L, owner.state.value.acceptedMessages)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun repeatingTheSameWorkflowStartsCleanButRecreationKeepsItsEdits() {
        owner.composerDrafts[session].edit("main page draft")
        val shortcut = QuickEntryContract.shortcutIntent(host, "explain this")
        val saved = Bundle()
        fun launch(state: Bundle? = null): String {
            val controller = Robolectric.buildActivity(QuickAskActivity::class.java, Intent(shortcut))
            if (state == null) controller.setup().visible()
            else controller.create(state).start().restoreInstanceState(state).resume().visible()
            renderedView = controller.get().window.decorView
            try {
                await { controller.get().assistantId != null }
                val id = requireNotNull(controller.get().assistantId)
                await { owner.composerDrafts[id].input.isNotEmpty() }
                assertNotEquals(session, id)
                assertEquals(if (state == null) "explain this" else "edited locally", owner.composerDrafts[id].input)
                assertEquals(session, owner.state.value.sessionId)
                assertTrue(owner.composerDrafts[id].images.isEmpty())
                assertEquals(0L, owner.state.value.acceptedMessages)
                if (state == null && saved.isEmpty) {
                    owner.composerDrafts[id].edit("edited locally")
                    controller.saveInstanceState(saved)
                }
                return id
            } finally {
                controller.pause().stop().destroy()
                renderedView = null
            }
        }
        val first = launch()
        assertEquals(first, launch(saved))
        assertNotEquals(first, launch())
        assertEquals("edited locally", store.composerDrafts.read(first).text)
        assertEquals("main page draft", owner.composerDrafts[session].input)
        assertTrue(store.sessionIds().isEmpty())
    }

    @Test fun singleTopVoiceWakeupAndWorkflowReplaceTheDraftEvenWhenAndroidReusesTheWindow() {
        val component = android.content.ComponentName(host, QuickAskActivity::class.java)
        assertEquals(android.content.pm.ActivityInfo.LAUNCH_SINGLE_TOP,
            host.packageManager.getActivityInfo(component, 0).launchMode)
        fun voice(text: String) = buildVoiceAssistWakeupIntent(host, Bundle().apply { putCharSequence(Intent.EXTRA_TEXT, text) })
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java, voice("first")).setup().visible()
        renderedView = controller.get().window.decorView
        try {
            fun awaitText(text: String): String {
                await { controller.get().assistantId?.let { owner.composerDrafts[it].input == text } == true }
                return requireNotNull(controller.get().assistantId)
            }
            val first = awaitText("first")
            owner.composerDrafts[first].edit("unsent change")
            controller.newIntent(voice("second"))
            val second = awaitText("second")
            assertNotEquals(first, second)
            controller.newIntent(QuickEntryContract.shortcutIntent(host, "workflow"))
            val third = awaitText("workflow")
            assertNotEquals(second, third)
            assertEquals("unsent change", owner.composerDrafts[first].input)
            assertEquals("second", owner.composerDrafts[second].input)
            assertEquals(session, owner.state.value.sessionId)
            assertTrue(store.sessionIds().isEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun newIntentDuringCaptureCannotAttachThePreviousScreenOrReportItsError() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        captureReply = {
            entered.complete(Unit)
            release.await()
            error("Old capture failed")
        }
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java, Intent(Intent.ACTION_ASSIST)).setup().visible()
        renderedView = controller.get().window.decorView
        try {
            await { controller.get().assistantId != null }
            val first = requireNotNull(controller.get().assistantId)
            val draft = owner.composerDrafts[first]
            draft.edit("keep first")
            QuickAskActivity::class.java.getDeclaredMethod("capture").apply { isAccessible = true }.invoke(controller.get())
            await { entered.isCompleted }
            controller.newIntent(QuickEntryContract.shortcutIntent(host, "fresh entry"))
            release.complete(Unit)
            await { !draft.importing && controller.get().assistantId?.let { owner.composerDrafts[it].input == "fresh entry" } == true }
            val second = requireNotNull(controller.get().assistantId)
            assertNotEquals(first, second)
            assertEquals("keep first", draft.input)
            assertTrue(owner.composerDrafts[second].images.isEmpty())
            assertNull(entryMessage(controller.get()))
            assertEquals(View.VISIBLE, controller.get().window.decorView.visibility)
            assertTrue(store.sessionIds().isEmpty())
        } finally { release.complete(Unit); controller.pause().stop().destroy() }
    }

    @Test fun restoredAssistantCannotImportThePreviousShareOrTriggerAnOldCapture() {
        val share = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "first share")
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, share).setup().visible()
        renderedView = first.get().window.decorView
        val saved = Bundle()
        val assistant: String
        try {
            await { entryMessage(first.get()) == R.string.quick_share_ready }
            first.newIntent(QuickEntryContract.shortcutIntent(host, "current workflow"))
            await { first.get().assistantId?.let { owner.composerDrafts[it].input == "current workflow" } == true }
            assistant = requireNotNull(first.get().assistantId)
            owner.composerDrafts[assistant].edit("edited")
            first.saveInstanceState(saved)
        } finally { first.pause().stop().destroy(); renderedView = null }
        val request = requireNotNull(saved.getString("share_request_id"))
        var captures = 0
        captureReply = { captures++; error("unexpected capture") }
        for (stale in listOf(share, QuickEntryContract.shortcutIntent(host, "old", attachScreenshot = true))) {
            val next = Robolectric.buildActivity(QuickAskActivity::class.java, stale)
                .create(saved).start().restoreInstanceState(saved).resume().visible()
            renderedView = next.get().window.decorView
            try {
                await { next.get().assistantId == assistant }
                compose.waitForIdle()
                repeat(8) { pump() }
                assertNull(importJob(next.get()))
                assertNull(store.composerDrafts.sharedImportSession(request))
                assertEquals("edited", owner.composerDrafts[assistant].input)
                assertNull(entryMessage(next.get()))
                assertEquals(0, captures)
            } finally { next.pause().stop().destroy(); renderedView = null }
        }
    }

    @Test fun processRestartRejectsStaleShareBeforeImportWithoutCreatingADraft() {
        val saved = Bundle()
        val gate = ChatSessionOwner::class.java.getDeclaredField("gate").apply { isAccessible = true }.get(owner) as Mutex
        assertTrue(gate.tryLock())
        try {
            val current = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "latest")
            Robolectric.buildActivity(QuickAskActivity::class.java, current).create().saveInstanceState(saved).destroy()
        } finally { gate.unlock() }
        val launch = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "earlier")
        val next = Robolectric.buildActivity(QuickAskActivity::class.java, launch)
            .create(saved).start().restoreInstanceState(saved).resume()
        try {
            await { entryMessage(next.get()) == R.string.quick_share_invalid }
            assertNull(store.composerDrafts.sharedImportSession(requireNotNull(saved.getString("share_request_id"))))
            assertEquals(session, owner.state.value.sessionId)
            assertEquals("", owner.composerDrafts[session].input)
            assertTrue(store.sessionIds().isEmpty())
        } finally { next.pause().stop().destroy() }
    }

    @Test fun completedShareReopensByReceiptEvenIfTheLaunchActionIsDifferent() {
        val saved = Bundle()
        val latest = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "latest")
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, latest).setup()
        try {
            await { entryMessage(first.get()) == R.string.quick_share_ready }
            first.saveInstanceState(saved)
        } finally { first.pause().stop().destroy() }
        val original = requireNotNull(owner.state.value.sessionId)
        owner.composerDrafts[original].edit("edited")
        runBlocking { owner.newSession().join() }
        assertNotEquals(original, owner.state.value.sessionId)
        val next = Robolectric.buildActivity(QuickAskActivity::class.java, Intent(Intent.ACTION_ASSIST))
            .create(saved).start().restoreInstanceState(saved).resume()
        try {
            await { entryMessage(next.get()) == R.string.quick_share_ready && owner.state.value.sessionId == original }
            assertEquals("edited", owner.composerDrafts[original].input)
            assertNull(next.get().assistantId)
            assertEquals(0L, owner.state.value.acceptedMessages)
        } finally { next.pause().stop().destroy() }
    }

    @Test fun receiptOnlyRestartInitializesTheColdOwnerAndPreservesEditedText() {
        val saved = Bundle()
        val share = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "original text")
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, share).setup()
        try {
            await { entryMessage(first.get()) == R.string.quick_share_ready }
            first.saveInstanceState(saved)
        } finally { first.pause().stop().destroy() }
        val target = requireNotNull(owner.state.value.sessionId)
        owner.composerDrafts[target].edit("revised text")
        owner.composerDrafts.checkpoint()
        // Process death releases the previous owner's exclusive history handle. Reopen
        // the database so neither the receipt nor the revised draft can come from memory.
        store.close()
        store = AndroidAgentStore.open(host.noBackupFilesDir, BundledSQLiteDriver())
        service = runBlocking { HostToolBridgeRoot(budget).initialize { store } }
        ThetaApplication::class.java.getDeclaredField("hostToolsStartup").apply { isAccessible = true }
            .set(host, CompletableDeferred(service))
        val cold = ChatSessionOwner(scope, { service }, { error("No inference on restore") })
        assertNull(cold.composerStore)
        ThetaApplication::class.java.getDeclaredField("chat\$delegate").apply { isAccessible = true }.set(host, lazy { cold })
        val next = Robolectric.buildActivity(QuickAskActivity::class.java, Intent(Intent.ACTION_ASSIST))
            .create(saved).start().restoreInstanceState(saved).resume()
        try {
            await { entryMessage(next.get()) == R.string.quick_share_ready && cold.state.value.sessionId == target }
            assertEquals("revised text", cold.composerDrafts[target].input)
            assertEquals(0L, cold.state.value.acceptedMessages)
            assertTrue(store.sessionIds().isEmpty())
        } finally { next.pause().stop().destroy() }
    }

    @Test fun repeatedShareInTheSameWindowGetsANewReceiptAndNeverReusesTheOldText() {
        fun share(text: String) = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java, share("alpha")).setup().visible()
        renderedView = controller.get().window.decorView
        try {
            await { entryMessage(controller.get()) == R.string.quick_share_ready }
            val first = requireNotNull(owner.state.value.sessionId)
            controller.newIntent(share("beta"))
            await { owner.state.value.sessionId != first && entryMessage(controller.get()) == R.string.quick_share_ready }
            val second = requireNotNull(owner.state.value.sessionId)
            assertEquals("alpha", store.composerDrafts.read(first).text)
            assertEquals("beta", store.composerDrafts.read(second).text)
            assertTrue(store.sessionIds().isEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun independentSharesNeverBorrowAnActiveChatOrThePreviousShare() {
        holdModel = true
        runBlocking { owner.send("existing task").join() }
        await { owner.state.value.active }
        val execution = requireNotNull(owner.state.value.executionId)
        owner.composerDrafts[session].edit("next follow-up")
        fun share(text: String): String {
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            val controller = Robolectric.buildActivity(QuickAskActivity::class.java, intent).setup().visible()
            renderedView = controller.get().window.decorView
            try {
                await { entryMessage(controller.get()) == R.string.quick_share_ready }
                val target = requireNotNull(owner.state.value.sessionId)
                assertNotEquals(session, target)
                assertTrue(owner.state.value.messages.isEmpty())
                assertFalse(owner.state.value.active)
                assertTrue(session in owner.state.value.activeSessionIds)
                assertEquals(text, owner.composerDrafts[target].input)
                assertEquals(listOf(session), store.sessionIds())
                return target
            } finally {
                controller.pause().stop().destroy()
                renderedView = null
            }
        }
        try {
            val first = share("first selection")
            assertNotEquals(first, share("second selection"))
            assertEquals("first selection", store.composerDrafts.read(first).text)
            assertEquals("next follow-up", owner.composerDrafts[session].input)
        } finally {
            runBlocking { owner.stop(execution).join() }
            await { session !in owner.state.value.activeSessionIds }
        }
    }

    @Test fun selectedTextGetsItsOwnComposerWithoutSendingCapturingOrChangingTheSource() {
        owner.composerDrafts[session].edit("Before")
        val selected = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, "Selected").putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
            .putExtra(QuickEntryContract.EXTRA_INITIAL_TEXT, "ignored").putExtra(QuickEntryContract.EXTRA_AUTO_SEND, true)
            .putExtra(QuickEntryContract.EXTRA_ATTACH_SCREENSHOT, true)
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, selected).create()
        val saved = Bundle()
        first.saveInstanceState(saved)
        first.start().resume()
        await { entryMessage(first.get()) == R.string.quick_share_ready }
        val target = requireNotNull(owner.state.value.sessionId)
        assertNotEquals(session, target)
        assertEquals("Selected", store.composerDrafts.read(target).text)
        first.pause().stop().destroy()
        val second = Robolectric.buildActivity(QuickAskActivity::class.java, selected).create(saved).start().restoreInstanceState(saved).resume()
        try {
            repeat(10) { pump() }
            assertEquals(target, owner.state.value.sessionId)
            assertEquals("Selected", owner.composerDrafts[target].input)
            assertEquals("Before", owner.composerDrafts[session].input)
            assertTrue(owner.state.value.sessions.isEmpty())
            assertTrue(owner.composerDrafts[session].images.isEmpty())
            assertEquals(0L, owner.state.value.acceptedMessages)
            assertNull(shadowOf(second.get()).resultIntent)
        } finally { second.pause().stop().destroy() }
    }

    @Test fun lostEphemeralShareTargetStartsFreshInsteadOfBorrowingSelectedChat() {
        val saved = Bundle().apply {
            putString("entry_session", "uncommitted-before-process-death")
            putBoolean("entry_temporary", true)
            putString("share_request_id", "fresh-recovery")
        }
        owner.composerDrafts[session].edit("old context")
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "recovered")
        val window = Robolectric.buildActivity(QuickAskActivity::class.java, intent)
            .create(saved).start().restoreInstanceState(saved).resume().visible()
        renderedView = window.get().window.decorView
        try {
            await { entryMessage(window.get()) == R.string.quick_share_ready }
            val id = requireNotNull(store.composerDrafts.sharedImportSession("fresh-recovery"))
            assertNotEquals(session, id)
            assertEquals(id, owner.state.value.sessionId)
            assertEquals("recovered", owner.composerDrafts[id].input)
            assertEquals("old context", owner.composerDrafts[session].input)
            assertTrue(store.sessionIds().isEmpty())
        } finally { window.pause().stop().destroy() }
    }

    @Test fun staleSavedStateDoesNotReplayCompletedActivityShare() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "shared once")
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create()
        val saved = Bundle()
        first.saveInstanceState(saved)
        first.start().resume()
        await { entryMessage(first.get()) == R.string.quick_share_ready }
        val target = requireNotNull(owner.state.value.sessionId)
        assertNotEquals(session, target)
        assertEquals("shared once", store.composerDrafts.read(target).text)
        first.pause().stop().destroy()
        val second = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create(saved).start().restoreInstanceState(saved).resume()
        try {
            repeat(10) { pump() }
            assertEquals(target, owner.state.value.sessionId)
            assertEquals("shared once", owner.composerDrafts[target].input)
            assertEquals("shared once", store.composerDrafts.read(target).text)
            assertEquals("", store.composerDrafts.read(session).text)
            assertEquals(0L, owner.state.value.acceptedMessages)
        } finally { second.pause().stop().destroy() }
    }

    @Test fun deletedSessionCannotReplayShareFromStateSavedBeforeImport() = checkDeletedSessionReplay(false)

    @Test fun deletedSessionCannotReplayShareFromStateSavedAfterImport() = checkDeletedSessionReplay(true)

    private fun checkDeletedSessionReplay(completed: Boolean) {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "shared then deleted")
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, intent)
        val saved = Bundle()
        try {
            if (completed) {
                first.create().start().resume()
                await { entryMessage(first.get()) == R.string.quick_share_ready }
                first.saveInstanceState(saved)
                assertEquals(owner.state.value.sessionId, saved.getString("entry_session"))
                assertTrue(saved.getBoolean("share_consumed"))
            } else {
                // create() starts receiveShare immediately; PAUSED only controls the main
                // looper, not open() on Dispatchers.IO. Hold the owner's operation gate so
                // state is saved before target selection/import on every host speed.
                val gate = ChatSessionOwner::class.java.getDeclaredField("gate")
                    .apply { isAccessible = true }.get(owner) as Mutex
                assertTrue(gate.tryLock())
                try {
                    first.create()
                    first.saveInstanceState(saved)
                    assertNull(saved.getString("entry_session"))
                    assertFalse(saved.getBoolean("share_consumed"))
                    assertNull(store.composerDrafts.sharedImportSession(requireNotNull(saved.getString("share_request_id"))))
                    assertEquals("", store.composerDrafts.read(session).text)
                } finally { gate.unlock() }
                first.start().resume()
                await { entryMessage(first.get()) == R.string.quick_share_ready }
            }
            val previous = session
            session = requireNotNull(owner.state.value.sessionId)
            assertNotEquals(previous, session)
            assertEquals("shared then deleted", store.composerDrafts.read(session).text)
        } finally { first.pause().stop().destroy() }
        val request = requireNotNull(saved.getString("share_request_id"))
        runBlocking { owner.deleteCurrentSession(session).join() }
        val next = requireNotNull(owner.state.value.sessionId)
        assertNotEquals(session, next)
        assertEquals(session, store.composerDrafts.sharedImportSession(request))
        val second = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create(saved).start().restoreInstanceState(saved).resume()
        try {
            await { importJob(second.get())?.isCompleted == true }
            assertEquals(R.string.quick_share_invalid, entryMessage(second.get()))
            assertEquals(next, owner.state.value.sessionId)
            assertEquals(session, store.composerDrafts.sharedImportSession(request))
            assertEquals("", owner.composerDrafts[next].input)
            assertEquals("", store.composerDrafts.read(next).text)
            assertEquals("", store.composerDrafts.read(session).text)
            assertEquals(0L, owner.state.value.acceptedMessages)
        } finally { second.pause().stop().destroy() }
    }

    @Test @Config(shadows = [QuickEntryTestApplication::class, PendingShareBinding::class])
    fun parserBindingTimeoutReportsFailureAndKeepsRequestRetryable() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse("content://external.files/one"))
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, intent).setup()
        val saved = Bundle()
        try {
            await { owner.state.value.sessionId != session && owner.composerDrafts[owner.state.value.sessionId].importing }
            session = requireNotNull(owner.state.value.sessionId)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
            await { importJob(first.get())?.isCompleted == true }
            assertEquals(R.string.quick_share_invalid, entryMessage(first.get()))
            assertFalse(owner.composerDrafts[session].importing)
            first.saveInstanceState(saved)
            assertFalse(saved.getBoolean("share_consumed"))
            assertNull(store.composerDrafts.sharedImportSession(requireNotNull(saved.getString("share_request_id"))))
        } finally { first.pause().stop().destroy() }
        val second = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create(saved).start().restoreInstanceState(saved).resume()
        try {
            await { owner.composerDrafts[session].importing }
            val job = requireNotNull(importJob(second.get()))
            second.pause().stop().destroy()
            await { job.isCompleted }
            assertTrue("Lifecycle destruction must cancel pending parsing", job.isCancelled)
            assertFalse(owner.composerDrafts[session].importing)
        } finally { if (!second.get().isDestroyed) second.pause().stop().destroy() }
    }

    private fun importJob(activity: QuickAskActivity) = QuickAskActivity::class.java.getDeclaredField("importJob")
        .apply { isAccessible = true }.get(activity) as? Job
    private fun entryMessage(activity: QuickAskActivity) = (QuickAskActivity::class.java.getDeclaredField("message\$delegate")
        .apply { isAccessible = true }.get(activity) as androidx.compose.runtime.State<*>).value

    private fun semantics(view: View): SemanticsOwner? {
        view.javaClass.methods.firstOrNull { it.name == "getSemanticsOwner" && it.parameterCount == 0 }
            ?.let { return it.invoke(view) as SemanticsOwner }
        if (view is android.view.ViewGroup) for (index in 0 until view.childCount)
            semantics(view.getChildAt(index))?.let { return it }
        return null
    }
    private fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
    private fun retryNode(): SemanticsNode? {
        compose.mainClock.advanceTimeBy(32)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        return semantics(requireNotNull(renderedView))?.let { owner ->
        nodes(owner.unmergedRootSemanticsNode).firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == host.getString(R.string.quick_share_retry) } == true
        }
        }
    }

    @Test fun restoredPendingShareSelectsOriginalSessionAndExpansionKeepsIt() = checkRestoredSession(false)
    @Test fun restoredCompletedShareUsesDurableReceiptTargetInsteadOfCurrentSession() = checkRestoredSession(true)

    private fun checkRestoredSession(completed: Boolean) {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "share for original")
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, intent)
        val saved = Bundle()
        if (completed) {
            first.create().saveInstanceState(saved).start().resume()
            try {
                await { entryMessage(first.get()) == R.string.quick_share_ready }
                session = requireNotNull(store.composerDrafts.sharedImportSession(requireNotNull(saved.getString("share_request_id"))))
            } finally { first.pause().stop().destroy() }
        } else {
            // create() starts the import on IO. Cancel it while selection is gated, otherwise
            // a committed receipt can legitimately override the pending target being tested.
            val gate = ChatSessionOwner::class.java.getDeclaredField("gate").apply { isAccessible = true }.get(owner) as Mutex
            assertTrue(gate.tryLock())
            try {
                first.create().saveInstanceState(saved).destroy()
            } finally { gate.unlock() }
            assertFalse(saved.getBoolean("share_consumed"))
            assertNull(store.composerDrafts.sharedImportSession(requireNotNull(saved.getString("share_request_id"))))
            saved.putString("entry_session", session)
        }
        runBlocking { owner.newSession().join() }
        val other = requireNotNull(owner.state.value.sessionId)
        val second = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create(saved).start().restoreInstanceState(saved).resume()
        try {
            await { entryMessage(second.get()) == R.string.quick_share_ready }
            assertEquals(session, owner.state.value.sessionId)
            assertEquals("share for original", owner.composerDrafts[owner.state.value.sessionId].input)
            assertEquals("", owner.composerDrafts[other].input)
            // Expansion must locate the same target even after another surface changes selection.
            runBlocking { owner.select(other).join() }
            QuickAskActivity::class.java.getDeclaredMethod("expand").apply { isAccessible = true }.invoke(second.get())
            await { second.get().isFinishing }
            assertEquals(session, owner.state.value.sessionId)
            val full = shadowOf(second.get()).nextStartedActivity
            assertEquals(QuickEntryContract.ACTION_FULL_CHAT, full.action)
            assertNotEquals(0, full.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
            assertEquals("share for original", store.composerDrafts.read(session).text)
        } finally { second.pause().stop().destroy() }
    }

    @Test fun busyDifferentSessionAllowsSharingIntoIdleTargetSession() {
        runBlocking { owner.newSession().join() }
        val other = requireNotNull(owner.state.value.sessionId)
        holdModel = true
        runBlocking { owner.send("busy task").join() }
        await { owner.state.value.active }
        val otherExec = requireNotNull(owner.state.value.executionId)
        val saved = Bundle().apply { putString("entry_session", session); putString("share_request_id", "parallel-request") }
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "parallel share")
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create(saved).start().restoreInstanceState(saved).resume().visible()
        try {
            await { entryMessage(controller.get()) == R.string.quick_share_ready }
            assertEquals(session, owner.state.value.sessionId)
            assertFalse(owner.state.value.active)
            assertTrue(other in owner.state.value.activeSessionIds)
            assertEquals("parallel share", owner.composerDrafts[session].input)
            assertEquals("parallel share", store.composerDrafts.read(session).text)
            assertEquals(session, store.composerDrafts.sharedImportSession("parallel-request"))
        } finally {
            controller.pause().stop().destroy()
            runBlocking { owner.stop(otherExec).join() }
            await { other !in owner.state.value.activeSessionIds }
        }
    }

    @Test fun unavailableTargetSessionShowsFailureAndRetryRestoresPendingShare() {
        runBlocking { owner.newSession().join() }
        val other = requireNotNull(owner.state.value.sessionId)
        holdModel = true
        runBlocking { owner.send("busy task").join() }
        await { owner.state.value.active }
        val otherExec = requireNotNull(owner.state.value.executionId)
        val target = "pending-target"
        val saved = Bundle().apply { putString("entry_session", target); putString("share_request_id", "pending-request") }
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "pending share")
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create(saved).start().restoreInstanceState(saved).resume().visible()
        renderedView = controller.get().window.decorView
        try {
            await { importJob(controller.get())?.isCompleted == true }
            assertEquals(R.string.quick_share_session_unavailable, entryMessage(controller.get()))
            assertEquals(other, owner.state.value.sessionId)
            assertNull(store.composerDrafts.sharedImportSession("pending-request"))
            assertEquals("", owner.composerDrafts[target].input)
            QuickAskActivity::class.java.getDeclaredMethod("expand").apply { isAccessible = true }.invoke(controller.get())
            await { importJob(controller.get())?.isCompleted == true }
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertFalse(controller.get().isFinishing)
            assertEquals(other, owner.state.value.sessionId)
            val retryState = Bundle(); controller.saveInstanceState(retryState)
            assertFalse(retryState.getBoolean("share_consumed"))
            assertEquals(target, retryState.getString("entry_session"))
            // Saving state moves ComponentActivity's lifecycle to CREATED; resume the
            // actual window before asserting and clicking its Compose content.
            controller.pause().resume().visible()
            repeat(5) { pump() }
            store.createHistory(target).close()
            // Use the same bounded frame/semantics inspection as QuickEntryLayoutTest.
            // Espresso's drain-until-idle loops on this resized Robolectric window.
            repeat(5) { pump() }
            val tree = nodes(requireNotNull(semantics(requireNotNull(renderedView))).unmergedRootSemanticsNode)
            tree.firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.ScrollBy)?.action }?.invoke(0f, 10_000f)
            await { retryNode() != null }
            var actionNode = requireNotNull(retryNode())
            assertTrue(actionNode.boundsInRoot.width > 0 && actionNode.boundsInRoot.height > 0)
            while (actionNode.config.getOrNull(SemanticsActions.OnClick) == null) actionNode = requireNotNull(actionNode.parent)
            assertTrue(requireNotNull(actionNode.config.getOrNull(SemanticsActions.OnClick)?.action).invoke())
            await { entryMessage(controller.get()) == R.string.quick_share_ready }
            assertEquals(target, owner.state.value.sessionId)
            assertTrue(other in owner.state.value.activeSessionIds)
            assertEquals("pending share", owner.composerDrafts[target].input)
            assertEquals("pending share", store.composerDrafts.read(target).text)
            assertEquals(target, store.composerDrafts.sharedImportSession("pending-request"))
            await { retryNode() == null }
        } finally {
            controller.pause().stop().destroy()
            runBlocking { owner.stop(otherExec).join() }
            await { other !in owner.state.value.activeSessionIds }
        }
    }

    @Test fun captureFailureRestoresWindowBusyStateAndFeedback() {
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java, Intent(Intent.ACTION_ASSIST)).setup()
        try {
            await { controller.get().assistantId != null }
            val assistant = requireNotNull(controller.get().assistantId)
            assertNotEquals(session, assistant)
            QuickAskActivity::class.java.getDeclaredMethod("capture").apply { isAccessible = true }.invoke(controller.get())
            await {
                QuickAskActivity::class.java.getDeclaredField("capturing\$delegate").let { field ->
                    field.isAccessible = true
                    !(field.get(controller.get()) as androidx.compose.runtime.State<*>).value.let { it as Boolean }
                } && !owner.composerDrafts[assistant].importing
            }
            val message = QuickAskActivity::class.java.getDeclaredField("message\$delegate").apply { isAccessible = true }
            assertEquals(R.string.quick_capture_failed, (message.get(controller.get()) as androidx.compose.runtime.State<*>).value)
            assertEquals(View.VISIBLE, controller.get().window.decorView.visibility)
            assertTrue(owner.composerDrafts[assistant].images.isEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun failedOversizeShareExpandsWithoutRetryAndReturnsToRecoverableShare() {
        val original = "draft ".repeat(5_333) + "xx"
        assertEquals(32_000, original.length)
        owner.composerDrafts[session].edit(original)
        owner.composerDrafts.checkpoint()
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "incoming")
        // A retry is bound to a previous import target. A brand new share must never append here.
        val prior = Bundle().apply { putString("entry_session", session) }
        val quick = Robolectric.buildActivity(QuickAskActivity::class.java, intent)
            .create(prior).start().restoreInstanceState(prior).resume()
        val saved = Bundle()
        try {
            await { importJob(quick.get())?.isCompleted == true }
            assertEquals(R.string.quick_share_invalid, entryMessage(quick.get()))
            quick.saveInstanceState(saved)
            val request = requireNotNull(saved.getString("share_request_id"))
            quick.pause().resume()
            QuickAskActivity::class.java.getDeclaredMethod("expand").apply { isAccessible = true }.invoke(quick.get())
            await { importJob(quick.get())?.isCompleted == true }
            val navigation = requireNotNull(shadowOf(quick.get()).nextStartedActivity)
            assertEquals(QuickEntryContract.ACTION_FULL_CHAT, navigation.action)
            assertEquals(0, navigation.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP)
            assertEquals(0, navigation.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
            assertFalse("The failed share remains below full chat", quick.get().isFinishing)
            assertEquals(R.string.quick_share_invalid, entryMessage(quick.get()))
            assertEquals(original, store.composerDrafts.read(session).text)
            assertNull(store.composerDrafts.sharedImportSession(request))
            quick.saveInstanceState(saved)
            quick.pause().stop()
            val full = Robolectric.buildActivity(MainActivity::class.java, navigation).setup().visible()
            try {
                compose.onNodeWithText(host.getString(R.string.quick_share_pending_navigation)).assertExists()
                compose.onNodeWithText(host.getString(R.string.quick_share_return)).performClick()
                assertTrue(full.get().isFinishing)
            } finally { full.pause().stop().destroy() }
        } finally { quick.destroy() }
        // Even process recreation preserves the failure and waits for an explicit retry.
        val restored = Robolectric.buildActivity(QuickAskActivity::class.java, intent)
            .create(saved).start().restoreInstanceState(saved).resume().visible()
        renderedView = restored.get().window.decorView
        try {
            repeat(5) { pump() }
            assertNull(importJob(restored.get()))
            assertEquals(R.string.quick_share_invalid, entryMessage(restored.get()))
            assertEquals(original, owner.composerDrafts[session].input)
            owner.composerDrafts[session].edit("edited")
            val tree = nodes(requireNotNull(semantics(requireNotNull(renderedView))).unmergedRootSemanticsNode)
            tree.firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.ScrollBy)?.action }?.invoke(0f, 10_000f)
            await { retryNode() != null }
            clickNode(requireNotNull(retryNode()))
            await { entryMessage(restored.get()) == R.string.quick_share_ready }
            assertTrue(store.composerDrafts.read(session).text.contains("incoming"))
            assertTrue(store.composerDrafts.read(session).text.contains("edited"))
            assertEquals(session, store.composerDrafts.sharedImportSession(requireNotNull(saved.getString("share_request_id"))))
            assertEquals(0L, owner.state.value.acceptedMessages)
        } finally { restored.pause().stop().destroy() }
    }

    private fun clickNode(node: SemanticsNode) {
        var actionNode = node
        while (actionNode.config.getOrNull(SemanticsActions.OnClick) == null) actionNode = requireNotNull(actionNode.parent)
        assertTrue(requireNotNull(actionNode.config.getOrNull(SemanticsActions.OnClick)?.action).invoke())
    }

    @Test fun runningQuickCaptureColdRecoveryIsVisibleAndRequiresExplicitUserDecision() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val bytes = byteArrayOf(1, 2, 3)
        captureReply = {
            entered.complete(Unit); release.await()
            ScreenReply(ToolResult(effect = ToolEffect.NONE).withContent(
                listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/png", bytes))))
        }
        val capture = scope.async { captureQuickAttachment(service, session) { ValidatedUserImage("image/png", 1, 1, it) } }
        withTimeout(5_000) { entered.await() }
        val running = store.records().single()
        assertEquals(Status.RUNNING, running.state)
        assertEquals(InstanceState.UNCONFIRMED, running.instance!!.state)
        // SQLite itself snapshots the live database/WAL while the real backend waits,
        // before exit cleanup. This also respects Windows' SQLite file range locks.
        val coldRoot = java.nio.file.Files.createTempDirectory("quick-cold").toFile()
        try {
            BundledSQLiteDriver().open(File(host.noBackupFilesDir, AgentDatabase.FILE_NAME).path).use { db ->
                db.prepare("VACUUM INTO ?").use { statement ->
                    statement.bindText(1, File(coldRoot, AgentDatabase.FILE_NAME).path)
                    statement.step()
                }
            }
        } finally { release.complete(Unit) }
        withTimeout(5_000) { capture.await() }
        budget.close(); store.close()
        store = AndroidAgentStore.open(coldRoot, BundledSQLiteDriver())
        budget = PluginExecutionBudget()
        var coldCaptures = 0
        val backend = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply {
                coldCaptures++
                return ScreenReply(ToolResult(effect = ToolEffect.NONE).withContent(
                    listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/png", bytes))))
            }
        }
        service = HostToolBridgeRoot(budget).initialize(screenTools = listOf(
            ScreenTool("screen_capture", ScreenController(backend, backend, { "unavailable" })))) { store }
        owner = ChatSessionOwner(scope, { service }, { error("No model in recovery") })
        owner.open().join()
        ThetaApplication::class.java.getDeclaredField("chat\$delegate").apply { isAccessible = true }.set(host, lazy { owner })
        ThetaApplication::class.java.getDeclaredField("hostToolsStartup").apply { isAccessible = true }.set(host, CompletableDeferred(service))
        assertEquals(session, owner.state.value.sessionId)
        val recovered = service.ledger.get(running.callId)!!
        assertEquals(Status.LOST, recovered.state)
        assertEquals(InstanceState.EXIT_CONFIRMED, recovered.instance!!.state)
        assertFalse(recovered.recoveryPending)
        assertTrue(service.ledger.pendingRecoveries().isEmpty())
        assertTrue(owner.state.value.recoveries.isEmpty())
        // Session and quick capture are immediately ready after cold start without manual recovery card.
        captureQuickAttachment(service, session) { ValidatedUserImage("image/png", 1, 1, it) }
        assertEquals(1, coldCaptures)
        owner.deleteCurrentSession(session).join()
        assertNotEquals(session, owner.state.value.sessionId)
        assertFalse(store.sessionIds().contains(session))
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun pickerCompletionDuringCapturePreservesFullDraftAndReportsFailureThenCanRetry() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        captureReply = {
            entered.complete(Unit); release.await()
            ScreenReply(ToolResult(effect = ToolEffect.NONE).withContent(
                listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/png", png))))
        }
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java, Intent(Intent.ACTION_ASSIST)).setup()
        val capture = QuickAskActivity::class.java.getDeclaredMethod("capture").apply { isAccessible = true }
        try {
            await { controller.get().assistantId != null }
            val assistant = requireNotNull(controller.get().assistantId)
            assertNotEquals(session, assistant)
            val draft = owner.composerDrafts[assistant]
            draft.edit("keep text")
            capture.invoke(controller.get())
            await { entered.isCompleted }
            draft.images = (1..4).map { PendingUserImage("picked-$it", "image/png", png) }
            owner.composerDrafts.checkpoint()
            val picked = draft.images.map { it.localId }
            release.complete(Unit)
            await { !draft.importing }
            assertEquals(picked, draft.images.map { it.localId })
            assertEquals(picked, store.composerDrafts.read(assistant).images.map { it.id })
            assertEquals("keep text", draft.input)
            assertEquals("keep text", store.composerDrafts.read(assistant).text)
            assertEquals(R.string.quick_capture_failed, entryMessage(controller.get()))
            assertEquals(View.VISIBLE, controller.get().window.decorView.visibility)
            // Removing one image allows a new capture without losing the other picker results.
            draft.images = draft.images.dropLast(1); owner.composerDrafts.checkpoint()
            capture.invoke(controller.get())
            await { !draft.importing }
            assertEquals(4, draft.images.size)
            assertEquals(picked.take(3), draft.images.take(3).map { it.localId })
            assertEquals(draft.images.map { it.localId }, store.composerDrafts.read(assistant).images.map { it.id })
            assertNull(entryMessage(controller.get()))
        } finally { release.complete(Unit); controller.pause().stop().destroy() }
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun ordinaryCameraResultSurvivesRecreation() = cameraAcrossRecreation(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun expandedCameraResultSurvivesRecreation() = cameraAcrossRecreation(true)

    private fun cameraAcrossRecreation(expanded: Boolean) {
        val camera = android.Manifest.permission.CAMERA
        if (expanded) shadowOf(host).grantPermissions(camera) else shadowOf(host).denyPermissions(camera)
        val intent = Intent(host, MainActivity::class.java).apply {
            if (expanded) action = QuickEntryContract.ACTION_FULL_CHAT
        }
        val first = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        renderedView = first.get().window.decorView
        val saved = Bundle()
        val requestCode: Int
        try {
            // Activity setup does not await the host's IO-backed plugin recovery. Camera result
            // recreation starts from a ready composer, not a tap racing cold-start admission.
            await { host.plugins.dataThemesReady && !owner.state.value.loading }
            val attachment = hasContentDescription(host.getString(R.string.chat_add_attachment)) and isEnabled()
            compose.waitUntil(5_000) { compose.onAllNodes(attachment).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(attachment).assertIsEnabled().performClick()
            compose.onNodeWithText(host.getString(R.string.chat_image_take_photo)).performClick()
            if (!expanded) {
                val permission = requireNotNull(shadowOf(first.get()).nextStartedActivityForResult)
                assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", permission.intent.action)
                assertArrayEquals(arrayOf(camera),
                    permission.intent.getStringArrayExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES"))
                shadowOf(host).grantPermissions(camera)
                first.get().onRequestPermissionsResult(permission.requestCode, arrayOf(camera),
                    intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
            }
            compose.waitForIdle()
            val started = requireNotNull(shadowOf(first.get()).nextStartedActivityForResult)
            requestCode = started.requestCode
            assertEquals(android.provider.MediaStore.ACTION_IMAGE_CAPTURE, started.intent.action)
            first.saveInstanceState(saved)
        } finally { first.pause().stop().destroy() }
        val restored = Robolectric.buildActivity(MainActivity::class.java, intent)
            .create(saved).start().restoreInstanceState(saved).resume().visible()
        renderedView = restored.get().window.decorView
        try {
            compose.waitForIdle()
            val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
            val dispatched = restored.get().activityResultRegistry.dispatchResult(requestCode, android.app.Activity.RESULT_OK,
                Intent().putExtra("data", bitmap))
            val deadline = System.nanoTime() + 5_000_000_000L
            while (owner.composerDrafts[session].images.isEmpty() && System.nanoTime() < deadline) { pump(); Thread.sleep(5) }
            val images = owner.composerDrafts[session].images.size
            assertTrue("The restored Activity must recognize the original result request", dispatched)
            assertEquals("A returned photo must reach its original composer after recreation", 1, images)
        } finally { restored.pause().stop().destroy() }
    }

    @Test fun latestFullChatRequestClearsThePreviousReturnNoticeEvenAfterProcessDeath() {
        val stale = Intent(host, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT)
            .putExtra(QuickEntryContract.PENDING_SHARE, true)
        val saved = Bundle()
        val first = Robolectric.buildActivity(MainActivity::class.java, Intent(stale)).setup().visible()
        try {
            compose.onNodeWithText(host.getString(R.string.quick_share_pending_navigation)).assertExists()
            first.newIntent(Intent(host, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT)
                .putExtra(QuickEntryContract.START_NEW, true))
            first.saveInstanceState(saved)
        } finally { first.pause().stop().destroy() }
        val restored = Robolectric.buildActivity(MainActivity::class.java, stale)
            .create(saved).start().restoreInstanceState(saved).resume().visible()
        try {
            compose.waitForIdle()
            compose.onNodeWithText(host.getString(R.string.quick_share_pending_navigation)).assertDoesNotExist()
            assertTrue(store.sessionIds().isEmpty())
        } finally { restored.pause().stop().destroy() }
    }

    @Test fun fullChatWaitsForResumeBeforeSwitchingFromAnExistingDraft() {
        owner.composerDrafts[session].edit("old draft")
        val intent = Intent(host, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT)
            .putExtra(QuickEntryContract.START_NEW, true)
            .putExtra(QuickEntryContract.EXTRA_INITIAL_TEXT, "voice prompt")
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).create().start().visible()
        renderedView = controller.get().window.decorView
        try {
            await { host.plugins.dataThemesReady }
            repeat(8) { pump() }
            assertEquals(session, owner.state.value.sessionId)
            controller.resume()
            await { owner.state.value.sessionId?.let { it != session && owner.composerDrafts[it].input == "voice prompt" } == true }
            assertEquals("old draft", owner.composerDrafts[session].input)
            assertTrue(store.sessionIds().isEmpty())
        } finally { controller.pause().stop().destroy(); renderedView = null }
    }

    @Test fun recreationBetweenSelectionAndPrefillKeepsTheChosenDraft() {
        // Hold the acknowledgement in the caller to reproduce a saved request whose
        // selection has already been published. The real route must not select twice.
        var acknowledgements = 0
        fun window(state: Bundle?) = Robolectric.buildActivity(ComponentActivity::class.java).apply {
            create(state)
            get().setContent {
                ChatScreen(host, owner.composerDrafts, wakeupRequest = WakeupRequest(1),
                    onWakeupConsumed = { acknowledgements++ }, onPlugins = {})
            }
            start()
            if (state != null) restoreInstanceState(state)
            resume().visible()
            renderedView = get().window.decorView
        }
        val saved = Bundle()
        val first = window(null)
        val target: String
        try {
            await { acknowledgements == 1 }
            target = requireNotNull(owner.state.value.sessionId)
            assertNotEquals(session, target)
            owner.composerDrafts[target].edit("edited here")
            first.saveInstanceState(saved)
        } finally { first.pause().stop().destroy(); renderedView = null }
        val next = window(saved)
        try {
            await { acknowledgements == 2 }
            assertEquals(target, owner.state.value.sessionId)
            assertEquals("edited here", owner.composerDrafts[target].input)
            assertTrue(store.sessionIds().isEmpty())
        } finally { next.pause().stop().destroy(); renderedView = null }
    }

    @Test fun pendingEmptyFullChatStillStartsFreshAfterRecreation() = restoreBeforeChatIsReady(null)

    @Test fun pendingFullChatRestoresOnlyTextThenKeepsUserEdits() = restoreBeforeChatIsReady("from assistant")

    private fun restoreBeforeChatIsReady(text: String?) {
        owner.composerDrafts[session].edit("original draft")
        val intent = Intent(host, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT)
            .putExtra(QuickEntryContract.START_NEW, true)
            .putExtra(QuickEntryContract.EXTRA_INITIAL_TEXT, text)
        val saved = Bundle()
        Robolectric.buildActivity(MainActivity::class.java, Intent(intent)).create().saveInstanceState(saved).destroy()
        val next = Robolectric.buildActivity(MainActivity::class.java, Intent(intent))
            .create(saved).start().restoreInstanceState(saved).resume().visible()
        renderedView = next.get().window.decorView
        val consumed = Bundle()
        val target: String
        try {
            await { owner.state.value.sessionId?.let { it != session && owner.composerDrafts[it].input == text.orEmpty() } == true }
            compose.waitForIdle()
            target = requireNotNull(owner.state.value.sessionId)
            owner.composerDrafts[target].edit("my edit")
            next.saveInstanceState(consumed)
        } finally { next.pause().stop().destroy(); renderedView = null }
        val last = Robolectric.buildActivity(MainActivity::class.java, Intent(intent))
            .create(consumed).start().restoreInstanceState(consumed).resume().visible()
        renderedView = last.get().window.decorView
        try {
            compose.waitForIdle()
            repeat(8) { pump() }
            assertEquals(target, owner.state.value.sessionId)
            assertEquals("my edit", owner.composerDrafts[target].input)
            assertEquals("original draft", owner.composerDrafts[session].input)
            assertEquals(0L, owner.state.value.acceptedMessages)
            assertTrue(store.sessionIds().isEmpty())
        } finally { last.pause().stop().destroy() }
    }

    @Test fun pendingVoiceTextSurvivesQuickRecreationExactlyOnce() {
        owner.composerDrafts[session].edit("full chat")
        val intent = buildVoiceAssistWakeupIntent(host, Bundle().apply { putString(Intent.EXTRA_TEXT, "new dictation") })
        val saved = Bundle()
        Robolectric.buildActivity(QuickAskActivity::class.java, Intent(intent)).create().saveInstanceState(saved).destroy()
        fun restored(state: Bundle) = Robolectric.buildActivity(QuickAskActivity::class.java, Intent(intent))
            .create(state).start().restoreInstanceState(state).resume().visible()
        val next = restored(saved)
        renderedView = next.get().window.decorView
        val consumed = Bundle()
        val target: String
        try {
            await { next.get().assistantId?.let { owner.composerDrafts[it].input == "new dictation" } == true }
            target = requireNotNull(next.get().assistantId)
            owner.composerDrafts[target].edit("edited voice")
            next.saveInstanceState(consumed)
        } finally { next.pause().stop().destroy(); renderedView = null }
        val last = restored(consumed)
        renderedView = last.get().window.decorView
        try {
            await { last.get().assistantId != null }
            compose.waitForIdle()
            assertEquals(target, last.get().assistantId)
            assertEquals("edited voice", owner.composerDrafts[target].input)
            assertEquals("full chat", owner.composerDrafts[session].input)
            assertEquals(session, owner.state.value.sessionId)
            assertEquals(0L, owner.state.value.acceptedMessages)
            assertTrue(store.sessionIds().isEmpty())
        } finally { last.pause().stop().destroy() }
    }

    @Test fun fullWakeupReplacesPreviousContextButExpansionDoesNot() {
        owner.composerDrafts[session].edit("earlier draft")
        val first = Robolectric.buildActivity(MainActivity::class.java,
            Intent(host, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT)
                .putExtra(QuickEntryContract.EXTRA_INITIAL_TEXT, "new request")).setup().visible()
        renderedView = first.get().window.decorView
        try {
            await { owner.state.value.sessionId != session && owner.composerDrafts[owner.state.value.sessionId].input == "new request" }
            val target = requireNotNull(owner.state.value.sessionId)
            assertEquals("earlier draft", owner.composerDrafts[session].input)
            assertTrue(store.sessionIds().isEmpty())
            first.newIntent(fullChatIntent(first.get(), pendingShare = false))
            repeat(10) { pump() }
            assertEquals(target, owner.state.value.sessionId)
            first.newIntent(fullChatIntent(first.get(), pendingShare = false, startNew = true))
            await { owner.state.value.sessionId != target }
            assertEquals("", owner.composerDrafts[owner.state.value.sessionId].input)
            assertTrue(store.sessionIds().isEmpty())
        } finally { first.pause().stop().destroy() }
    }

    @Test fun restoredExpansionDoesNotOverrideLaterPluginNavigation() {
        val intent = Intent(host, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT)
        val first = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        renderedView = first.get().window.decorView
        val saved = Bundle()
        // The closed chat drawer retains a clickable entry with the same label.
        // Track the plugin page title so route restoration is checked independently.
        val pluginTitle = hasText(host.getString(R.string.plugins_title)) and !hasClickAction()
        try {
            compose.onNodeWithContentDescription(host.getString(R.string.chat_open_drawer)).performClick()
            compose.onNodeWithText(host.getString(R.string.chat_plugins)).performClick()
            compose.onNode(pluginTitle).assertExists()
            first.saveInstanceState(saved)
        } finally { first.pause().stop().destroy() }
        val restored = Robolectric.buildActivity(MainActivity::class.java, intent)
            .create(saved).start().restoreInstanceState(saved).resume().visible()
        try {
            compose.onNode(pluginTitle).assertExists()
            compose.onNodeWithText(host.getString(R.string.market_discover)).assertExists()
            restored.newIntent(Intent(host, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT))
            compose.onNodeWithContentDescription(host.getString(R.string.chat_add_attachment)).assertExists()
            compose.onNode(pluginTitle).assertDoesNotExist()
            compose.onNodeWithText(host.getString(R.string.market_discover)).assertDoesNotExist()
        } finally { restored.pause().stop().destroy() }
    }

    @Test fun expandingClosesCodePageAndClearsItsJournal() = checkExpansion(false)
    @Test fun expandingClosesDataPageAndClearsItsJournal() = checkExpansion(true)

    @Test fun revokedCodePageDisposesWithoutWaitingForHostAnimation() = checkExpansion(false, revoke = true)
    @Test fun revokedDataPageDisposesWithoutWaitingForHostAnimation() = checkExpansion(true, revoke = true)

    private fun checkExpansion(data: Boolean, revoke: Boolean = false) {
        val restored = scope.launch { host.plugins.restore() }
        await { restored.isCompleted }
        owner.composerDrafts[session].edit("keep my draft")
        owner.composerDrafts.checkpoint()
        var disposed = false
        val pageId = if (data) "test.entrydata" else "test.entrycode"
        if (data) {
            val bytes = ByteArrayOutputStream().also { output -> ZipOutputStream(output).use { zip ->
                val manifest = """{"schema":1,"type":"data","id":"$pageId","name":"Data page","version":"1","versionCode":1,"apiLevel":1}"""
                for ((path, text) in listOf("theta-plugin.json" to manifest, "skills/example/SKILL.md" to "Example")) {
                    zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray()); zip.closeEntry()
                }
            } }.toByteArray()
            val catalog = PluginDataCatalog(host.filesDir, 1)
            val stage = catalog.stage(bytes.inputStream())
            val selection = catalog.install(stage, stage.sha256, true)
            val page = ManagedPluginData(selection, false)
            host.plugins.dataPlugins.add(page)
            host.plugins.dataInventory.add(ManagedDataRecord(PluginDataRecord(pageId, selection.state, selection), page))
        } else {
            val context = HostPluginContext(pageId, host, File(host.filesDir, "code-test").apply { mkdirs() }, scope, budget,
                PluginSettingsStorage(File(host.filesDir, "code-test"), androidPluginSettingsCipher(pageId)), onFault = {})
            context.register(object : SettingsPage {
                override val id = "entry-page"
                override val title = "Open code page"
                @Composable override fun Content() {
                    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { disposed = true } }
                    Text("Code page visible")
                }
            })
            context.activateExtensions()
            host.plugins.plugins.add(ManagedPlugin(PluginManifest(pageId, "Code page", "1", 1, 1, "test.Entry"), PluginState())
                .apply { runtime = PluginRuntime(context, 1).apply { active = true } })
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        renderedView = controller.get().window.decorView
        try {
            compose.onNodeWithContentDescription(host.getString(R.string.chat_open_drawer)).performClick()
            compose.onNodeWithText(host.getString(R.string.chat_plugins)).performClick()
            val name = if (data) "Data page" else "Code page"
            val action = if (data) host.getString(R.string.view_data_content) else "Open code page"
            val entry = compose.onNodeWithText(name).performScrollTo().assertHasClickAction()
            assertEquals(action, entry.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label)
            entry.performClick()
            if (data) compose.onNodeWithText(host.getString(R.string.data_plain_text_notice)).assertExists()
            else compose.onNodeWithText("Code page visible").assertExists()
            if (revoke) {
                compose.mainClock.autoAdvance = false
                compose.runOnIdle {
                    if (data) host.plugins.dataPlugins.clear() else host.plugins.plugins.clear()
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                }
                compose.mainClock.advanceTimeByFrame()
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                if (!data) assertTrue("Revoked code must dispose in the next composition", disposed)
            } else {
                controller.newIntent(Intent(host, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT))
                repeat(10) { pump() }
                compose.onNodeWithText("keep my draft").assertExists()
            }
            if (data) compose.onNodeWithText(host.getString(R.string.data_plain_text_notice)).assertDoesNotExist()
            else compose.onNodeWithText("Code page visible").assertDoesNotExist()
            assertEquals(session, owner.state.value.sessionId)
            assertEquals("keep my draft", store.composerDrafts.read(session).text)
            val stateField = PluginCrashRecovery::class.java.getDeclaredField("state").apply { isAccessible = true }
            val recovery = stateField.get(host.crashRecovery)
            val recoverySession = recovery.javaClass.getDeclaredField("session").apply { isAccessible = true }.get(recovery)
            assertNull(recoverySession.javaClass.getDeclaredField("page").apply { isAccessible = true }.get(recoverySession))
        } finally { controller.pause().stop().destroy() }
    }
}
