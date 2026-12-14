package io.github.bytejuno.thetacore.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.terminal.TerminalScreen
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.workspace.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DailyToolsScreenTest {
    @get:Rule val rule = createEmptyComposeRule()
    @get:Rule val temp = TemporaryFolder()
    private fun render(content: @Composable () -> Unit, verify: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent { ThetaTheme { content() } } })
            rule.waitForIdle()
            verify(activity)
        } finally { controller.pause().stop().destroy() }
    }
    private fun waitText(value: String) {
        rule.waitUntil(10000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun capture(name: String) {
        val root = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(root, name).outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun workspaceFiltersOpensPreviewsReturnsAndCreatesFolders() {
        val root = temp.newFolder()
        val manager = WorkspaceManager(root, FileWorkspaceConfigStore(temp.newFolder().resolve("settings.json")))
        root.resolve("会议记录").mkdir()
        root.resolve("会议记录/周一.txt").writeText("讨论下周的安排")
        root.resolve("旅行计划.md").writeText("周五出发")
        root.resolve("读书笔记").mkdir()
        root.resolve("十二月开支.csv").writeText("1200,1800")
        var terminal = false
        render({ WorkspaceScreen(manager, {}, {}, { terminal = true }) }) { activity ->
            waitText("旅行计划.md")
            capture("tools-workspace.png")
            rule.onNode(hasSetTextAction()).performTextInput("会议")
            rule.onNodeWithText("旅行计划.md").assertDoesNotExist()
            rule.onNodeWithText("会议记录").performClick()
            waitText("周一.txt")
            rule.onNodeWithText("周一.txt").performClick()
            waitText("讨论下周的安排")
            rule.onNodeWithText(activity.getString(R.string.close)).performClick()
            rule.onNodeWithText(activity.getString(R.string.files_up)).performClick()
            waitText("旅行计划.md")
            rule.onNodeWithText(activity.getString(R.string.files_create)).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("归档")
            rule.onNodeWithText(activity.getString(R.string.files_create_done)).performClick()
            waitText("归档")
            assertTrue(root.resolve("归档").isDirectory)
            rule.onNodeWithText(activity.getString(R.string.console_title)).performClick()
            assertTrue(terminal)
        }
    }

    @Test fun terminalStartsInSelectedModeSendsLineAndStopsOnlyTheChosenSession() {
        val bridge = TestTerminal()
        render({ TerminalScreen(bridge, {}, {}) }) { activity ->
            waitText("同步日志")
            rule.onNode(hasSetTextAction()).performTextInput("cat")
            rule.onNodeWithText(activity.getString(R.string.console_linux)).performClick()
            capture("tools-terminal.png")
            rule.onNodeWithText(activity.getString(R.string.console_start)).performClick()
            waitText("等待输入")
            assertEquals(TerminalMode.LINUX, bridge.request?.mode)
            assertEquals("cat", bridge.request?.command)
            rule.onNode(hasSetTextAction()).performTextInput("hello")
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_send)).performClick()
            waitText("hello")
            assertEquals("hello", bridge.received)
            rule.onNodeWithText(activity.getString(R.string.console_stop)).performClick()
            waitText("同步日志")
            assertEquals("mine", bridge.stopped)
        }
    }

    private class TestTerminal : TerminalBridge {
        @Volatile var request: TerminalExecRequest? = null
        @Volatile var stopped: String? = null
        @Volatile var received = "等待输入"
        override suspend fun startSession(request: TerminalExecRequest, label: String?): TerminalSessionInfo {
            this.request = request
            return terminalSessionInfo("mine", mode = request.mode)
        }
        override suspend fun listSessions() = buildList {
            add(terminalSessionInfo("other", "同步日志"))
            if (request != null && stopped == null) add(terminalSessionInfo("mine", mode = requireNotNull(request).mode))
        }
        override suspend fun readSessionOutput(sessionId: String, offset: Long, maxChars: Int) =
            terminalOutputChunk(sessionId, received, received.length.toLong(), running = true)
        override suspend fun writeSessionInput(sessionId: String, input: String, appendNewline: Boolean) {
            check(sessionId == "mine" && appendNewline)
            received = input
        }
        override suspend fun stopSession(sessionId: String): Boolean { stopped = sessionId; return true }
        override suspend fun stopAllSessions(): Int = error("Unexpected global stop")
        override suspend fun linuxEnvironment(): LinuxEnvironmentInfo = error("Unexpected environment access")
        override suspend fun exec(request: TerminalExecRequest): TerminalExecResult = error("Unexpected foreground command")
    }
}
