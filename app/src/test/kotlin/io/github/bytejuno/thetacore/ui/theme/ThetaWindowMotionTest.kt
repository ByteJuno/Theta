package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.nio.file.Files

/** Robolectric cannot render the platform magnifier. Selection handles keep their real windows/input. */
@Implements(android.widget.Magnifier::class)
class MotionSelectionMagnifier {
    @Implementation fun show(sourceX: Float, sourceY: Float) = Unit
    @Implementation fun show(sourceX: Float, sourceY: Float, windowX: Float, windowY: Float) = Unit
    @Implementation fun update() = Unit
    @Implementation fun dismiss() = Unit
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThetaWindowMotionTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun screen(content: @Composable () -> Unit, test: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent(content) })
            rule.waitForIdle()
            test(activity)
        } finally {
            rule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
        }
    }

    private fun startExit(change: () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.runOnIdle {
            change()
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        // 48 ms: well before SESSION_EXIT (120 ms) or PAGE_EXIT (180 ms).
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
    }

    @Test fun sessionSwitchRemovesOutlineWindowBeforeExitCompletes() = outline(false)

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseLargeTextSessionSwitchRemovesOutlineWindow() = outline(true)

    private fun outline(hyper: Boolean) {
        val messages = listOf(
            message(Role.USER, textPart("First question")), message(Role.ASSISTANT, textPart("First answer")),
            message(Role.USER, textPart("Second question")), message(Role.ASSISTANT, textPart("Second answer")),
        )
        // Obtain a genuine history cursor rather than mocking cursor internals.
        val folder = Files.createTempDirectory("theta-window-history")
        val store = AndroidAgentStore.open(folder.toFile(), BundledSQLiteDriver())
        val history = store.createHistory("one")
        try {
            messages.forEach { history.append(history.revision(), listOf(it)) }
            val older = requireNotNull(history.page(null, 1).older)
            var snapshot by mutableStateOf(snapshot().copy(chat = ChatState(
                loading = false, sessionId = "one", messages = messages, older = older,
            )))
            val loadedSessions = mutableListOf<String?>()
            screen(content = {
                val colors = thetaBrandScheme(hyper)
                CompositionLocalProvider(LocalThetaThemeTokens provides thetaTokens(colors).copy(
                    uiStyle = if (hyper) UiStyle.HYPER else UiStyle.MATERIAL3),
                    LocalDensity provides Density(1f, if (hyper) 1.6f else 1f),
                    top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled provides squircleShaderSupported) {
                    val callbacks = actions().copy(older = { loadedSessions += snapshot.chat.sessionId })
                    MaterialTheme(colorScheme = colors) { Surface { ChatNavigationHost(snapshot, callbacks) { _, _, _, trail ->
                        Column(Modifier.fillMaxSize()) { ChatReadingFlow(snapshot, callbacks, trail = trail) }
                    } } }
                }
            }) { activity ->
                rule.onRoot().performTouchInput { swipeLeft() }
                val load = hasText(activity.getString(R.string.chat_nav_load_older_search))
                rule.onNode(load).assertIsDisplayed().performTouchInput { click() }
                assertEquals("Active outline still loads the active session", "one", loadedSessions.last())
                rule.onNode(hasSetTextAction()).performTextInput("question")
                rule.onNode(hasSetTextAction()).assertIsFocused()
                capture("trail-" + if (hyper) "zh-dark-large" else "en-light", isRoot())
                loadedSessions.clear()
                startExit {
                    snapshot = snapshot.copy(chat = snapshot.chat.copy(sessionId = "two", older = null))
                }
                val staleActions = rule.onAllNodes(load).fetchSemanticsNodes().size
                // Exercise the actual touch path if a regression leaves the old Android window alive.
                if (staleActions > 0) rule.onNode(load).performTouchInput { click() }
                rule.onNode(isRoot()).performTouchInput { click(center) }
                assertTrue("Outgoing outline must never call current-session older: $loadedSessions", loadedSessions.isEmpty())
                assertEquals("No outgoing window accessibility actions", 0, staleActions)
                rule.onNodeWithText(activity.getString(R.string.chat_nav_outline)).assertDoesNotExist()
                rule.onAllNodes(isDialog()).assertCountEquals(0)
                rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
                rule.onAllNodesWithText("Second answer").assertCountEquals(1)
                capture("outline-exit-${if (hyper) "zh-dark-large" else "en-light"}", isRoot())
            }
        } finally { history.close(); store.close(); folder.toFile().deleteRecursively() }
    }

    @Test fun sessionSwitchRemovesMessagePopupBeforeExitCompletes() {
        val answer = message(Role.ASSISTANT, textPart("Answer"))
        // Story notes give this answer a real overflow action in addition to direct regeneration.
        val story = io.github.bytejuno.thetacore.agent.ledger.CharacterChat("jun",
            io.github.bytejuno.thetacore.agent.ledger.CharacterCard("Jun"), "Kai", notes = "First day.")
        var snapshot by mutableStateOf(snapshot().copy(chat = ChatState(loading = false, sessionId = "one",
            messages = listOf(answer), character = story)))
        val forks = mutableListOf<ChatForkPoint>()
        screen(content = {
            MaterialTheme { Column(Modifier.fillMaxSize()) {
                ChatReadingFlow(snapshot, actions().copy(fork = { point, _ -> forks += point },
                    saveStory = { _, _, _, _, _ -> true }))
            } }
        }) { activity ->
            val more = activity.getString(R.string.chat_message_actions)
            val regenerate = activity.getString(R.string.chat_controls_regenerate)
            rule.onNodeWithContentDescription(more).performTouchInput { click() }
            rule.onNodeWithText(regenerate).assertIsEnabled().performTouchInput { click() }
            assertEquals(listOf("one"), forks.map { it.sessionId })
            forks.clear()
            rule.onNodeWithContentDescription(more).performTouchInput { click() }
            rule.onNodeWithText(regenerate).assertIsDisplayed()
            startExit { snapshot = snapshot.copy(chat = snapshot.chat.copy(sessionId = "two")) }
            val staleActions = rule.onAllNodesWithText(regenerate).fetchSemanticsNodes().size
            if (staleActions > 0) rule.onNodeWithText(regenerate).performTouchInput { click() }
            rule.onNode(isRoot()).performTouchInput { click(center) }
            assertTrue("Outgoing popup must not fork: $forks", forks.isEmpty())
            assertEquals("Popup must be removed, not animated closed", 0, staleActions)
            rule.onAllNodes(isPopup()).assertCountEquals(0)
            rule.mainClock.autoAdvance = true
            rule.onNodeWithContentDescription(more).performTouchInput { click() }
            rule.onNodeWithText(regenerate).performTouchInput { click() }
            assertEquals("New session menu remains usable", listOf("two"), forks.map { it.sessionId })
        }
    }

    @Test @Config(shadows = [MotionSelectionMagnifier::class])
    fun sessionSwitchRemovesTextSelectionHandlesBeforeExitCompletes() {
        var snapshot by mutableStateOf(snapshot().copy(chat = ChatState(loading = false, sessionId = "one",
            messages = listOf(message(Role.USER, textPart("Selection text"))))))
        screen(content = {
            MaterialTheme { Column(Modifier.fillMaxSize()) { ChatReadingFlow(snapshot, actions()) } }
        }) { activity ->
            rule.onNodeWithText("Selection text").performTouchInput { longClick() }
            rule.onNodeWithText(activity.getString(R.string.chat_controls_select_text)).performTouchInput { click() }
            rule.onNode(hasText("Selection text") and hasAnyAncestor(isDialog())).performTouchInput { longClick() }
            rule.onAllNodes(isPopup()).assertCountEquals(2)
            startExit { snapshot = snapshot.copy(chat = snapshot.chat.copy(sessionId = "two")) }
            rule.onAllNodes(isPopup()).assertCountEquals(0)
        }
    }

    @Test fun parentRouteExitRemovesFocusedDialogWhilePageStillDraws() {
        var plugins by mutableStateOf(false)
        var open by mutableStateOf(false)
        var focused = false
        var calls = 0
        var liveChat = false
        screen(content = {
            MaterialTheme { Box(Modifier.fillMaxSize()) { ThetaHostRoutes(plugins) { page ->
                if (!page) {
                    DisposableEffect(Unit) { liveChat = true; onDispose { liveChat = false } }
                    Column { Text("Chat body"); Button({ open = true }) { Text("Open dialog") } }
                    if (open) ThetaPageWindow { Dialog(onDismissRequest = { open = false }) {
                        Surface(Modifier.width(300.dp).height(180.dp)) { Column {
                            TextField("", {}, Modifier.onFocusChanged { focused = it.isFocused })
                            TextButton({ calls++ }) { Text("Confirm old") }
                        } }
                    } }
                } else Text("Plugins body")
            } } }
        }) { _ ->
            rule.onNodeWithText("Open dialog").performTouchInput { click() }
            rule.onNode(hasSetTextAction()).performTouchInput { click() }
            assertTrue(focused)
            val dialog = requireNotNull(ShadowDialog.getLatestDialog())
            startExit { plugins = true }
            assertTrue("The old page is still drawing during the assertion", liveChat)
            val stale = rule.onAllNodesWithText("Confirm old").fetchSemanticsNodes().size
            if (stale > 0) rule.onNodeWithText("Confirm old").performTouchInput { click() }
            assertEquals(0, calls)
            assertEquals(0, stale)
            assertFalse(dialog.isShowing)
            rule.onAllNodes(isDialog()).assertCountEquals(0)
            rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        }
    }

    private fun capture(name: String, matcher: SemanticsMatcher) {
        System.getenv("THETA_MOTION_EVIDENCE")?.let { directory ->
            File(directory, "$name.png").outputStream().use {
                check(rule.onNode(matcher).captureToImage().asAndroidBitmap()
                    .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    private fun snapshot() = ChatUiSnapshot(ChatState(loading = false), ModelSelectionState(), ChatApprovalSettings(),
        ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0)
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })
}
