package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.plugin.DataPersona
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.ExternalSessionGroup
import io.github.bytejuno.thetacore.sdk.ExternalSessionItem
import io.github.bytejuno.thetacore.ui.theme.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatReadingDesignTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    @Test fun englishLightReadingFlow() = exercise(false, false, 1f)
    @Test fun inspectorSwipeTabsAndTerminalAction() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val state = ChatState(loading = false, sessionId = "s", sessions = listOf(
                io.github.bytejuno.thetacore.agent.run.SessionPreview("s", "Current project")))
            var terminals = 0
            val callbacks = actions().copy(openTerminal = { terminals++ })
            val snapshot = ChatUiSnapshot(state, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                "", ChatDraftSnapshot("", emptyList(), null), 2)
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { ChatNavigationHost(snapshot, callbacks) { _, _, _ ->
                    androidx.compose.material3.Text("Reading area", androidx.compose.ui.Modifier.fillMaxSize())
                } }
            } })
            rule.onNodeWithText("Reading area").performTouchInput { swipeLeft(startX = right - 12f, endX = centerX) }
            rule.onNodeWithText("Current project").assertIsDisplayed()
            rule.onNodeWithText("No usage reported yet").assertExists()
            rule.onNodeWithText("Tasks").performClick()
            rule.onNodeWithText("No background task events in this conversation.").assertExists()
            rule.onNodeWithText("Tools").performClick()
            rule.onNodeWithText("2 enabled").assertExists()
            rule.onNodeWithText("Terminal").performClick()
            rule.waitForIdle()
            assertEquals(1, terminals)
            rule.onNodeWithText("Conversation details").assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun chineseDarkReadingFlow() = exercise(true, true, 1f)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseSmallScreenLargeText() = exercise(true, true, 1.6f)
    @Test @Config(qualifiers = "en-w640dp-h360dp-land-mdpi")
    fun englishLandscapeReadingFlow() = exercise(false, false, 1f)

    @Test fun markdownTableToolFoldingAndNoTopFullAutoBanner() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val catalog = ProviderCatalog(listOf(ConfiguredProvider(ProviderConnection("local", "Local", "https://example.invalid"),
                listOf(EnabledModel("Atlas")))), ModelBindings(ModelRef("local", "Atlas")))
            val b1 = callBinding("local", "req1", "res1", 0, "w1")
            val b2 = callBinding("local", "req2", "res2", 0, "w2")
            val c1 = toolCallPart(b1, "Step one", "{}")
            val c2 = toolCallPart(b2, "Step two", "{}")
            fun doneRecord(b: CallBinding, name: String) = InvocationRecord(2, 1,
                InvocationInput(BindingValue.copyOf(b), "chain", "s", "run", "step", 0, "{}", null, false, Risk.READ, modelName = name),
                null, Status.SUCCEEDED, Risk.READ, null, null, emptyList(), null,
                LogicalResult(Status.SUCCEEDED, Effect.NONE, "ok", false), emptyList(), null, false, false)
            val messages = listOf(
                message(Role.USER, textPart("Audit pages")),
                message(Role.ASSISTANT, c1),
                message(Role.ASSISTANT, c2),
                message(Role.ASSISTANT, textPart("| Page | Note |\n|---|---|\n| Home | Looks sharp |")),
            )
            val state = ChatState(loading = false, sessionId = "s", messages = messages,
                records = mapOf(b1.callId to doneRecord(b1, c1.name), b2.callId to doneRecord(b2, c2.name)), historyRevision = 1)
            view.setContent {
                ThetaTheme(systemDark = true) {
                    DefaultChatSurface(ChatUiSnapshot(state, ModelSelectionState(catalog), ChatApprovalSettings(mode = ApprovalMode.FULL_AUTO),
                        ChatPersonaState(), "", ChatDraftSnapshot("", emptyList(), null), 0), actions())
                }
            }
            rule.waitUntil(5000) { rule.onAllNodes(hasText("|---|", substring = true)).fetchSemanticsNodes().isEmpty() }
            rule.onNodeWithText("Looks sharp").assertIsDisplayed()
            rule.onAllNodes(hasText("Full auto", substring = true, ignoreCase = true)).assertCountEquals(0)
            val summary = rule.onNodeWithText(activity.getString(R.string.chat_tool_steps_completed, 2))
            summary.assertIsDisplayed()
            rule.onAllNodes(hasText("Step one", substring = true)).assertCountEquals(0)
            summary.performClick()
            rule.onNode(hasText("Step one", substring = true)).assertIsDisplayed()
            rule.onNode(hasText("Step two", substring = true)).assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun hyperChatModelPersonaAndComposer() = exercise(false, false, 1f, hyper = true)

    @Test fun externalSessionGroupRendersInDrawerAndOpensSession() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val group = object : ExternalSessionGroup {
                override val id = "hapi_sessions"
                override val groupTitle = "HAPI"
                override suspend fun loadSessions(): List<ExternalSessionItem> = listOf(
                    ExternalSessionItem("s-1", "osaka-lab", "claude · ai-work", badge = "Running", active = true),
                )
                @Composable override fun SessionDetail(sessionId: String, onBack: () -> Unit) = Unit
            }
            var opened: Pair<ExternalSessionGroup, String>? = null
            val snapshot = ChatUiSnapshot(
                chat = ChatState(loading = false, sessionId = "s", historyRevision = 1),
                models = ModelSelectionState(),
                approval = ChatApprovalSettings(),
                persona = ChatPersonaState(),
                stream = "",
                draft = ChatDraftSnapshot("", emptyList(), null),
                enabledPlugins = 1,
                externalSessionGroups = listOf(group),
            )
            val uiActions = actions().copy(openExternalSession = { g, id -> opened = g to id })
            view.setContent {
                ThetaTheme(systemDark = true) {
                    DefaultChatSurface(snapshot, uiActions)
                }
            }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick()
            rule.waitUntil(5000) {
                rule.onAllNodesWithText("osaka-lab").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("HAPI").assertIsDisplayed()
            rule.onNodeWithText("osaka-lab").assertIsDisplayed().performClick()
            rule.waitUntil(5000) { opened != null }
            assertEquals("s-1", opened?.second)
            assertSame(group, opened?.first)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun backgroundCompletionReturnsToUiThreadBeforeUpdatingChat() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        // Hold IO until the first frame is visible, then verify the continuation is queued
        // back onto the test UI thread before it changes state or schedules layout.
        val release = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.atomic.AtomicBoolean()
        val resumedOnMain = java.util.concurrent.atomic.AtomicReference<Boolean>()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                var loaded by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        started.set(true)
                        check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    resumedOnMain.set(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                    loaded = true
                }
                ThetaTheme { androidx.compose.material3.Text(if (loaded) "Loaded" else "Loading") }
            }
            rule.onNodeWithText("Loading").assertIsDisplayed()
            rule.waitUntil(5000) { started.get() }
            release.countDown()
            rule.waitUntil(5000) { resumedOnMain.get() != null }
            assertEquals("Async UI continuation must run on the UI thread", true, resumedOnMain.get())
            rule.onNodeWithText("Loaded").assertIsDisplayed()
        } finally {
            release.countDown()
            controller.pause().stop().destroy()
        }
    }

    private fun exercise(zh: Boolean, dark: Boolean, scale: Float, hyper: Boolean = false) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            if (hyper) kotlinx.coroutines.runBlocking {
                themePreferenceStore(activity).setUiStyle(UiStyle.HYPER)
            }
            var catalog by mutableStateOf(ProviderCatalog(listOf(ConfiguredProvider(ProviderConnection("local", "Local", "https://example.invalid"),
                listOf(EnabledModel("Atlas"), EnabledModel("Nova")))), ModelBindings(ModelRef("local", "Atlas"))))
            val binding = callBinding("local", "request", "response", 0, "wire")
            val call = toolCallPart(binding, if (zh) "阅读资料" else "Read documents", "{}")
            val record = InvocationRecord(2, 1,
                InvocationInput(BindingValue.copyOf(binding), "chain", "s", "run", "step", 0, "{}", null, false, Risk.READ, modelName = call.name),
                null, Status.SUCCEEDED, Risk.READ, null, null, emptyList(), null,
                LogicalResult(Status.SUCCEEDED, Effect.NONE, "done", false), emptyList(), null, false, false)
            val messages = listOf(
                message(Role.USER, textPart(if (zh) "帮我整理资料，列出需要跟进的事项。" else "Review these documents and list the next steps.")),
                message(Role.ASSISTANT, call),
                message(Role.ASSISTANT, textPart(if (zh) "整理好了，有 **2 件事需要跟进**：\n\n1. **确认交付范围**\n\n先和团队对齐待确认的需求。\n\n2. **补充真机测试**\n\n记录通知和后台运行的验证结果。" else "There are **two things to follow up**:\n\n1. **Confirm the delivery scope**\n\nAlign the remaining requirements with the team.\n\n2. **Complete device testing**\n\nRecord notification and background results.")),
            )
            var state by mutableStateOf(ChatState(loading = false, sessionId = "s", messages = messages,
                records = mapOf(binding.callId to record), contextWindowTokens = 8192, historyRevision = 1))
            var draft by mutableStateOf("")
            var persona by mutableStateOf(ChatPersonaState(listOf(DataPersona("writer", if (zh) "写作助手" else "Writer", "help")), busy = false))
            var sent = 0
            var stopped = 0
            var renderedStyle = UiStyle.MATERIAL3
            var model: ModelRef? = null
            val actions = actions().copy(edit = { draft = it }, send = { sent++ }, stop = { stopped++ },
                newSession = {
                    draft = ""
                    state = state.copy(sessionId = "fresh", messages = emptyList(), records = emptyMap())
                },
                selectModel = {
                    model = it
                    catalog = catalog.copy(bindings = catalog.bindings.copy(activeChatModelRef = it))
                },
                selectPersona = { persona = persona.copy(selection = PersonaSelection(id = it)) })
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = dark) {
                        renderedStyle = LocalThetaThemeTokens.current.uiStyle
                        DefaultChatSurface(ChatUiSnapshot(state, ModelSelectionState(catalog), ChatApprovalSettings(), persona,
                            "", ChatDraftSnapshot(draft, emptyList(), null), 0), actions)
                    }
                }
            }
            if (hyper) rule.waitUntil(5000) { renderedStyle == UiStyle.HYPER }
            fun capture(name: String, node: SemanticsNodeInteraction = rule.onRoot()) {
                val directory = System.getenv(if (hyper) "THETA_HYPER_EVIDENCE" else "THETA_UI_EVIDENCE") ?: return
                val config = activity.resources.configuration
                val file = File(directory, "${if (hyper) "hyper-" else ""}${if (zh) "zh" else "en"}-${if (dark) "dark" else "light"}-${config.screenWidthDp}-${config.screenHeightDp}-$scale-$name.png")
                requireNotNull(file.parentFile).mkdirs()
                file.outputStream().use { check(node.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
            }
            val send = rule.onNodeWithContentDescription(activity.getString(R.string.chat_send))
            send.assertIsDisplayed().assertIsNotEnabled()
            assertTrue(send.fetchSemanticsNode().boundsInRoot.width >= 48)
            assertTrue(send.fetchSemanticsNode().boundsInRoot.height >= 48)
            rule.waitUntil(5000) { rule.onAllNodes(hasText("**", substring = true)).fetchSemanticsNodes().isEmpty() }
            capture("conversation")
            val editor = rule.onNode(hasSetTextAction())
            editor.performClick().performTextInput("next")
            send.assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(1, sent) }
            rule.runOnIdle { state = state.copy(active = true) }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_stop)).assertIsDisplayed()
            capture("running")
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_stop)).assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals(1, stopped); state = state.copy(active = false) }
            rule.onNodeWithText("Atlas").performClick()
            rule.onNodeWithText(if (zh) "写作助手" else "Writer").assertIsDisplayed().performClick()
            rule.onNode(isSelected() and hasText(if (zh) "写作助手" else "Writer")).assertIsDisplayed()
            capture("picker", rule.onNode(isDialog()))
            rule.onNodeWithText("Nova").performScrollTo().assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals(ModelRef("local", "Nova"), model) }
            // A persisted selection closes the sheet, leaving model and persona in the toolbar.
            rule.waitUntil(5000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_new)).performClick()
            rule.onNodeWithText(activity.getString(R.string.reading_welcome)).assertIsDisplayed()
            capture("welcome")
        } finally { controller.pause().stop().destroy() }
    }
}
