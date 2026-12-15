package io.github.bytejuno.thetacore.mcp

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class McpCallsScreenTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun render(incoming: Boolean, verify: (McpCalls) -> Unit) {
        var time = 1_797_440_000_000L
        var nanos = 0L
        val history = McpCalls({ time }, { nanos })
        val outside = history.connect("server")
        runBlocking {
            history.record(null, "host/calendar", { false }) { nanos += 5_000_000L }
            time += 20_000
            history.record(outside, "forecast", { false }) { nanos += 140_000_000L }
            time += 15_000
            history.record(outside, "search_notes", { true }) { nanos += 38_000_000L }
            time += 3000
            history.record(null, "host/project_files", { false }) { nanos += 15_000_000L }
        }
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { McpCallsScreen(history, mapOf("server" to "Studio"), incoming) {} }
            } })
            rule.waitForIdle()
            verify(history)
        } finally { controller.pause().stop().destroy() }
    }

    private fun capture(name: String) {
        val root = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(root, name).outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun searchesAcrossToolAndConnectionAndClearsHiddenRowsOnlyAfterConfirmation() = render(false) { history ->
        rule.onNodeWithText("4 条记录，1 条异常").assertExists()
        capture("calls-all.png")
        rule.onNodeWithText("异常").performClick()
        rule.onNodeWithText("search_notes").assertExists()
        rule.onNodeWithText("forecast").assertDoesNotExist()
        rule.onNodeWithText("调用外部").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("studio FORE")
        rule.onNodeWithText("forecast").assertExists()
        rule.onNodeWithText("search_notes").assertDoesNotExist()
        capture("calls-filtered.png")
        rule.onNodeWithText("清空记录").performClick()
        rule.onNodeWithText("取消").performClick()
        assertEquals(4, history.rows.value.size)
        rule.onNodeWithText("清空记录").performClick()
        rule.onNode(hasText("清空记录") and hasAnyAncestor(isDialog())).performClick()
        rule.onNodeWithText("暂无调用记录").assertExists()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        assertTrue(history.rows.value.isEmpty())
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-night-mdpi")
    fun remoteEntryDefaultsToIncomingOnCompactDarkScreen() = render(true) {
        rule.onNodeWithText("host/project_files").assertExists()
        rule.onNodeWithText("search_notes").assertDoesNotExist()
        capture("calls-incoming.png")
        rule.onNodeWithText("Outgoing").performClick()
        rule.onNodeWithText("search_notes").assertExists()
        rule.onNodeWithText("host/calendar").assertDoesNotExist()
    }
}
