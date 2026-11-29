package io.github.bytejuno.thetacore.entry

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.sdk.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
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
    @get:Rule val compose = createEmptyComposeRule()
    private var renderedView: View? = null
    private fun pump() {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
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
    private val budget = PluginExecutionBudget()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var session: String
    private var captureReply: (suspend () -> ScreenReply)? = null

    @Before fun prepare() = runBlocking {
        host = RuntimeEnvironment.getApplication() as ThetaApplication
        store = AndroidAgentStore.open(host.noBackupFilesDir, BundledSQLiteDriver())
        val backend = object : ScreenControlBackend {
            override val ready get() = captureReply != null
            override suspend fun execute(action: ScreenAction): ScreenReply = captureReply?.invoke() ?: error("Unavailable")
        }
        val service = HostToolBridgeRoot(budget).initialize(screenTools = listOf(
            ScreenTool("screen_capture", ScreenController(backend, backend, { "unavailable" })))) { store }
        owner = ChatSessionOwner(scope, { service }, { error("Must not invoke a model") })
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

    @Test fun staleSavedStateDoesNotReplayCompletedActivityShare() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "shared once")
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create()
        val saved = Bundle()
        first.saveInstanceState(saved)
        first.start().resume()
        await { store.composerDrafts.read(session).text == "shared once" }
        first.pause().stop().destroy()
        val second = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create(saved).start().restoreInstanceState(saved).resume()
        try {
            repeat(10) { pump() }
            assertEquals("shared once", owner.composerDrafts[session].input)
            assertEquals("shared once", store.composerDrafts.read(session).text)
            assertEquals(0L, owner.state.value.acceptedMessages)
        } finally { second.pause().stop().destroy() }
    }

    @Test fun deletedSessionCannotReplayShareFromStateSavedBeforeImport() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "shared then deleted")
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create()
        val saved = Bundle()
        first.saveInstanceState(saved)
        assertNull(saved.getString("entry_session"))
        assertFalse(saved.getBoolean("share_consumed"))
        first.start().resume()
        await { store.composerDrafts.read(session).text == "shared then deleted" }
        val request = requireNotNull(saved.getString("share_request_id"))
        first.pause().stop().destroy()
        runBlocking { owner.deleteCurrentSession(session).join() }
        val next = requireNotNull(owner.state.value.sessionId)
        assertNotEquals(session, next)
        assertEquals(session, store.composerDrafts.sharedImportSession(request))
        val second = Robolectric.buildActivity(QuickAskActivity::class.java, intent).create(saved).start().restoreInstanceState(saved).resume()
        try {
            await { importJob(second.get())?.isCompleted == true }
            assertEquals("", owner.composerDrafts[next].input)
            assertEquals("", store.composerDrafts.read(next).text)
            assertEquals("", store.composerDrafts.read(session).text)
        } finally { second.pause().stop().destroy() }
    }

    @Test @Config(shadows = [QuickEntryTestApplication::class, PendingShareBinding::class])
    fun parserBindingTimeoutReportsFailureAndKeepsRequestRetryable() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse("content://external.files/one"))
        val first = Robolectric.buildActivity(QuickAskActivity::class.java, intent).setup()
        val saved = Bundle()
        try {
            await { owner.composerDrafts[session].importing }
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

    @Test fun captureFailureRestoresWindowBusyStateAndFeedback() {
        val controller = Robolectric.buildActivity(QuickAskActivity::class.java, Intent(Intent.ACTION_ASSIST)).setup()
        try {
            await { owner.state.value.sessionId != null }
            QuickAskActivity::class.java.getDeclaredMethod("capture").apply { isAccessible = true }.invoke(controller.get())
            await {
                QuickAskActivity::class.java.getDeclaredField("capturing\$delegate").let { field ->
                    field.isAccessible = true
                    !(field.get(controller.get()) as androidx.compose.runtime.State<*>).value.let { it as Boolean }
                } && !owner.composerDrafts[session].importing
            }
            val message = QuickAskActivity::class.java.getDeclaredField("message\$delegate").apply { isAccessible = true }
            assertEquals(R.string.quick_capture_failed, (message.get(controller.get()) as androidx.compose.runtime.State<*>).value)
            assertEquals(View.VISIBLE, controller.get().window.decorView.visibility)
            assertTrue(owner.composerDrafts[session].images.isEmpty())
        } finally { controller.pause().stop().destroy() }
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
            val draft = owner.composerDrafts[session]
            draft.edit("keep text")
            capture.invoke(controller.get())
            await { entered.isCompleted }
            draft.images = (1..4).map { PendingUserImage("picked-$it", "image/png", png) }
            owner.composerDrafts.checkpoint()
            val picked = draft.images.map { it.localId }
            release.complete(Unit)
            await { !draft.importing }
            assertEquals(picked, draft.images.map { it.localId })
            assertEquals(picked, store.composerDrafts.read(session).images.map { it.id })
            assertEquals("keep text", draft.input)
            assertEquals("keep text", store.composerDrafts.read(session).text)
            assertEquals(R.string.quick_capture_failed, entryMessage(controller.get()))
            assertEquals(View.VISIBLE, controller.get().window.decorView.visibility)
            // Removing one image allows a new capture without losing the other picker results.
            draft.images = draft.images.dropLast(1); owner.composerDrafts.checkpoint()
            capture.invoke(controller.get())
            await { !draft.importing }
            assertEquals(4, draft.images.size)
            assertEquals(picked.take(3), draft.images.take(3).map { it.localId })
            assertEquals(draft.images.map { it.localId }, store.composerDrafts.read(session).images.map { it.id })
            assertNull(entryMessage(controller.get()))
        } finally { release.complete(Unit); controller.pause().stop().destroy() }
    }

    @Test fun expandingClosesCodePageAndClearsItsJournal() = checkExpansion(false)
    @Test fun expandingClosesDataPageAndClearsItsJournal() = checkExpansion(true)

    private fun checkExpansion(data: Boolean) {
        val restored = scope.launch { host.plugins.restore() }
        await { restored.isCompleted }
        owner.composerDrafts[session].edit("keep my draft")
        owner.composerDrafts.checkpoint()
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
                @Composable override fun Content() { Text("Code page visible") }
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
            val label = if (data) host.getString(R.string.view_data_content) else "Open code page"
            compose.onNodeWithText(label).performScrollTo().performClick()
            if (data) compose.onNodeWithText(host.getString(R.string.data_plain_text_notice)).assertExists()
            else compose.onNodeWithText("Code page visible").assertExists()
            controller.newIntent(Intent(host, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT))
            repeat(10) { pump() }
            compose.onNodeWithText("keep my draft").assertExists()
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
