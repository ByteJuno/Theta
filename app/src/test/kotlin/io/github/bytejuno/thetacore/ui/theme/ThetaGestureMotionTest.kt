package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThetaGestureMotionTest {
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
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
    }

    @Test fun pointerStartedOnOutgoingHostPageCannotCompleteAction() {
        var plugins by mutableStateOf(false)
        var calls = 0
        var oldLive = false
        screen({ MaterialTheme {
            ThetaHostRoutes(plugins) { page ->
                if (!page) {
                    DisposableEffect(Unit) { oldLive = true; onDispose { oldLive = false } }
                    Button({ calls++ }) { Text("Old action") }
                } else Text("New page")
            }
        } }) {
            rule.onNodeWithText("Old action").performTouchInput { click() }
            assertEquals(1, calls)
            calls = 0
            val center = rule.onNodeWithText("Old action").fetchSemanticsNode().boundsInRoot.center
            rule.onRoot().performTouchInput { down(center) }
            startExit { plugins = true }
            assertTrue(oldLive)
            rule.onRoot().performTouchInput { up() }
            rule.waitForIdle()
            assertEquals("Retired page must cancel an already pressed button", 0, calls)
        }
    }

    @Test fun pointerStartedOnOlderHistoryCannotLoadNewSession() {
        val folder = Files.createTempDirectory("theta-gesture-history")
        val store = AndroidAgentStore.open(folder.toFile(), BundledSQLiteDriver())
        val history = store.createHistory("one")
        try {
            repeat(3) { history.append(history.revision(), listOf(message(Role.USER, textPart("Message $it")))) }
            val cursor = requireNotNull(history.page(null, 1).older)
            var snapshot by mutableStateOf(snapshot().copy(chat = ChatState(loading = false, sessionId = "one",
                messages = listOf(message(Role.USER, textPart("Current question"))), older = cursor)))
            val loads = mutableListOf<String?>()
            screen({ MaterialTheme { Column(Modifier.fillMaxSize()) {
                ChatReadingFlow(snapshot, actions().copy(older = { loads += snapshot.chat.sessionId }))
            } } }) { activity ->
                val older = rule.onNodeWithText(activity.getString(R.string.chat_older))
                loads.clear()
                older.assertIsDisplayed().performTouchInput { click() }
                assertEquals(listOf("one"), loads)
                loads.clear()
                val center = older.fetchSemanticsNode().boundsInRoot.center
                rule.onRoot().performTouchInput { down(center) }
                startExit { snapshot = snapshot.copy(chat = snapshot.chat.copy(sessionId = "two", older = null)) }
                rule.onRoot().performTouchInput { up() }
                rule.waitForIdle()
                assertTrue("Old history press must not call current-session actions", loads.isEmpty())
            }
        } finally { history.close(); store.close(); folder.toFile().deleteRecursively() }
    }

    private fun snapshot() = ChatUiSnapshot(ChatState(loading = false), ModelSelectionState(), ChatApprovalSettings(),
        ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0)
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })
}
