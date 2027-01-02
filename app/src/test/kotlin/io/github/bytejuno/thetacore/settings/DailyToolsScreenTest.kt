package io.github.bytejuno.thetacore.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.terminal.TerminalScreen
import io.github.bytejuno.thetacore.terminal.SharedFolders
import io.github.bytejuno.thetacore.terminal.SharedFolder
import io.github.bytejuno.thetacore.terminal.ManualTerminalRequest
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
    private fun capture(name: String, dialog: Boolean = false) {
        val root = System.getenv("THETA_UI_EVIDENCE") ?: return
        val node = if (dialog) rule.modalCaptureTarget() else rule.onRoot()
        File(root, name).outputStream().use {
            check(node.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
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

    @Test fun workspaceChangesShowReadOnlyBeforeAndAfterForSelectedFolder() {
        val root = temp.newFolder().canonicalFile
        val manager = WorkspaceManager(root, FileWorkspaceConfigStore(temp.newFolder().resolve("settings.json")))
        val file = root.resolve("src/note.txt")
        file.parentFile!!.mkdirs()
        file.writeText("before\n")
        kotlinx.coroutines.runBlocking { manager.operations.editFile("src/note.txt", "before", "after") }
        render({ WorkspaceScreen(manager, {}, {}, {}) }) { activity ->
            waitText("src")
            rule.onNodeWithText(activity.getString(R.string.workspace_changes)).performClick()
            waitText(activity.getString(R.string.changes_root, root.path))
            rule.onNodeWithText("src/note.txt").performClick()
            waitText("before")
            waitText("after")
            rule.onNodeWithContentDescription(activity.getString(R.string.changes_list)).performClick()
            waitText(activity.getString(R.string.changes_scope, CHANGE_HISTORY_LIMIT))
            assertEquals("after\n", file.readText())
        }
    }

    @Test fun manualSharesSearchToggleAndSelectPreservesDraftAndPinsRerun() {
        val bridge = TestTerminal().apply { finished = true }
        val workspace = temp.newFolder("Workspace").canonicalFile
        val volume = temp.newFolder("Volume").canonicalFile
        val store = SharedFolders(temp.root.resolve("folders.json"), { workspace }, { listOf(volume) })
        val folders = (1..10).map { SharedFolder("设计稿$it", volume.resolve("sketch$it").apply { mkdir() }.path, it <= 3) }
        folders.forEach { store.update(null, it) }
        assertTrue(folders[3].directory.delete())
        render({ TerminalScreen(bridge, {}, {}, folderStore = store) }) { activity ->
            waitText("同步日志")
            rule.onNode(hasSetTextAction()).performTextInput("pwd")
            rule.onNodeWithText("共享文件夹").performClick()
            waitText("设计稿1")
            capture("folders-list.png", dialog = true)
            val search = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            search.performTextInput("sketch9")
            waitText("设计稿9")
            rule.onNodeWithContentDescription("在 Linux 中共享 设计稿9").performClick()
            waitText("/shared/设计稿9")
            capture("folders-search.png", dialog = true)
            rule.onNodeWithText("设计稿9").assertIsNotSelected()
                .assert(hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)))
                .performClick()
            waitText("设计稿9 · Linux 共享 4 项")
            rule.onNodeWithText("pwd").assertExists()
            rule.onNodeWithText(activity.getString(R.string.console_linux)).performClick()
            rule.onNodeWithText(activity.getString(R.string.console_start)).performClick()
            waitText("编辑后重新运行")
            assertEquals(folders[8].path, bridge.request?.workingDirectory)
            val manual = bridge.request as ManualTerminalRequest
            assertEquals(4, manual.mounts.size)
            store.update(manual.mounts.last(), null)
            rule.onNodeWithText("编辑后重新运行").performClick()
            rule.onNodeWithText("重新运行").performClick()
            waitText(activity.getString(R.string.shared_changed))
            assertEquals(1, bridge.starts)
        }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-night-mdpi")
    fun compactSharedFolderCanBeAddedRenamedAndRemovedWithoutLosingContents() {
        val bridge = TestTerminal()
        val workspace = temp.newFolder("Workspace").canonicalFile
        val notes = workspace.resolve("Notes").apply { mkdir() }
        val file = notes.resolve("draft.txt").apply { writeText("keep") }
        val store = SharedFolders(temp.root.resolve("folders.json"), { workspace }, { emptyList() })
        render({ TerminalScreen(bridge, {}, {}, folderStore = store) }) { activity ->
            fun click(id: Int) {
                val title = activity.getString(id)
                waitText(title)
                rule.onNode(hasText(title) and hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
            }
            waitText("同步日志")
            rule.onNodeWithText("Shared folders").performClick()
            click(R.string.shared_add)
            waitText("Notes")
            rule.onNodeWithText("Notes").performClick()
            rule.waitUntil(5000) { rule.onAllNodes(hasText(activity.getString(R.string.project_use)) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            click(R.string.project_use)
            waitText("Linux path /shared/Notes")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Journal")
            click(R.string.shared_save)
            rule.waitUntil(5000) { rule.onAllNodesWithContentDescription("Edit Journal").fetchSemanticsNodes().isNotEmpty() }
            capture("folders-night.png", dialog = true)
            rule.onNodeWithContentDescription("Edit Journal").performClick()
            click(R.string.shared_remove)
            waitText(activity.getString(R.string.shared_remove_help, "Journal"))
            click(R.string.shared_remove_done)
            waitText(activity.getString(R.string.shared_empty))
            assertTrue(store.read().isEmpty())
            assertEquals("keep", file.readText())
        }
    }

    @Test fun shortcutOpensProjectShellAndAcceptsKeyboardSendWithoutStartupForm() {
        val bridge = TestTerminal()
        val project = temp.newFolder("notes").canonicalFile
        render({ TerminalScreen(bridge, {}, {}, project.path, directShell = true) }) { activity ->
            waitText("等待输入")
            assertEquals(TerminalMode.SHELL, bridge.request?.mode)
            assertEquals(project.path, bridge.request?.workingDirectory)
            rule.onNodeWithText(activity.getString(R.string.console_command)).assertDoesNotExist()
            val line = rule.onNode(hasSetTextAction())
            line.performTextInput("pwd")
            line.performImeAction()
            rule.waitUntil(5000) { bridge.lastInput == Triple("mine", "pwd", true) }
            assertEquals(1, bridge.starts)
            capture("terminal-shortcut.png")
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

    @Test fun directoryFiltersByStatusAndPathAndEachSessionKeepsItsOwnUnsentLine() {
        val bridge = TestTerminal().apply { extra = true }
        render({ TerminalScreen(bridge, {}, {}) }) { activity ->
            fun switch() = rule.onNodeWithContentDescription(activity.getString(R.string.console_directory)).performClick()
            waitText("同步日志")
            rule.onNodeWithText("同步日志").performClick()
            waitText("等待输入")
            rule.onNode(hasSetTextAction()).performTextInput("draft one")
            switch()
            waitText("运行中 2")
            capture("terminal-directory.png", dialog = true)
            rule.onNodeWithText("已结束 12").performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("rEpo 归档11")
            rule.onNodeWithText("归档11").assertExists()
            rule.onNodeWithText("归档1").assertDoesNotExist()
            rule.onNodeWithText("运行中 2").performClick()
            rule.onNodeWithText("没有匹配的会话").assertExists()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("web")
            rule.onNodeWithText("网页预览").performClick()
            waitText("服务已启动")
            rule.onNodeWithText("等待输入").assertDoesNotExist()
            rule.onNodeWithText("draft one").assertDoesNotExist()
            rule.onNode(hasSetTextAction()).performTextInput("draft two")
            rule.onNodeWithText("Tab").performClick()
            rule.waitUntil(5000) { bridge.lastInput != null }
            assertEquals(Triple("web", "\t", false), bridge.lastInput)
            rule.onNodeWithText("draft two").assertExists()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_send)).performClick()
            waitText(activity.getString(R.string.console_error))
            rule.onNodeWithText("draft two").assertExists()
            switch()
            rule.onNodeWithText("同步日志").performClick()
            waitText("等待输入")
            rule.onNodeWithText("draft one").assertExists()
            rule.onNodeWithText("draft two").assertDoesNotExist()
            switch()
            rule.onNodeWithText("网页预览").performClick()
            waitText("服务已启动")
            rule.onNodeWithText("draft two").assertExists()
        }
    }

    @Test fun pausingOutputKeepsTheVisibleTextUntilJumpToLatest() {
        val bridge = TestTerminal().apply { received = (1..45).joinToString("\n") { "构建进度  $it / 100" } }
        render({ TerminalScreen(bridge, {}, {}) }) { activity ->
            waitText("同步日志")
            rule.onNodeWithText("同步日志").performClick()
            val old = bridge.received
            waitText(old)
            capture("terminal-output.png")
            rule.onNodeWithText(old).performTouchInput { swipeDown() }
            waitText("回到最新")
            bridge.received = "保存完成"
            rule.onNodeWithContentDescription(activity.getString(R.string.mcp_refresh)).performClick()
            waitText("有新输出")
            rule.onNodeWithText(old).assertExists()
            rule.onNodeWithText("保存完成").assertDoesNotExist()
            capture("terminal-paused.png")
            rule.onNodeWithText("回到最新").performClick()
            waitText("保存完成")
            rule.onNodeWithText(old).assertDoesNotExist()
        }
    }

    @Test fun rerunReviewsTheCommandAndRechecksOriginalFolderWithoutStoppingPriorSession() {
        val bridge = TestTerminal().apply { finished = true }
        val folder = temp.newFolder("docs").canonicalFile
        render({ TerminalScreen(bridge, {}, {}, folder.path) }) { activity ->
            waitText("同步日志")
            rule.onNode(hasSetTextAction()).performTextInput("echo Original")
            rule.onNodeWithText("添加名称").performClick()
            rule.onAllNodes(hasSetTextAction())[1].performTextInput("本地任务")
            rule.onNodeWithText(activity.getString(R.string.console_start)).performClick()
            waitText("编辑后重新运行")
            rule.onNodeWithText("编辑后重新运行").performClick()
            rule.onNodeWithText("echo Original").assertExists()
            assertEquals(1, bridge.starts)
            rule.onNodeWithText(activity.getString(R.string.cancel)).performClick()
            assertEquals(1, bridge.starts)
            rule.onNodeWithText("编辑后重新运行").performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("echo Next")
            assertTrue(folder.delete())
            rule.onNodeWithText("重新运行").performClick()
            waitText(activity.getString(R.string.console_error))
            assertEquals(1, bridge.starts)
            rule.onNodeWithText("echo Next").assertExists()
            assertTrue(folder.mkdir())
            rule.onNodeWithText("重新运行").performClick()
            rule.waitUntil(5000) { bridge.starts == 2 }
            assertEquals("本地任务", bridge.lastLabel)
            assertEquals("echo Next", bridge.request?.command)
            assertEquals(folder.path, bridge.request?.workingDirectory)
            assertNull(bridge.stopped)
            waitText("第二次输出")
            rule.onNodeWithContentDescription(activity.getString(R.string.console_directory)).performClick()
            rule.onNodeWithText("已结束 2").performClick()
            rule.onNode(hasText("本地任务") and hasAnyAncestor(isDialog())).performClick()
            waitText("等待输入")
        }
    }

    @Test fun defaultWorkspaceAliasUsesTheOriginalCanonicalLocationOnRerun() {
        val folder = temp.newFolder("default").canonicalFile
        val bridge = TestTerminal().apply {
            finished = true
            defaultDirectory = folder.resolve(".").path
        }
        render({ TerminalScreen(bridge, {}, {}) }) { activity ->
            waitText("同步日志")
            rule.onNode(hasSetTextAction()).performTextInput("pwd")
            rule.onNodeWithText(activity.getString(R.string.console_start)).performClick()
            waitText("编辑后重新运行")
            bridge.defaultDirectory = temp.newFolder("other").path
            rule.onNodeWithText("编辑后重新运行").performClick()
            rule.onNodeWithText("重新运行").performClick()
            waitText("第二次输出")
            assertEquals(folder.path, bridge.request?.workingDirectory)
        }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-night-mdpi")
    fun compactNightDirectoryCanSwitchToCompletedTaskAndNeverReplaysToolCommands() {
        val bridge = TestTerminal().apply { extra = true }
        render({ TerminalScreen(bridge, {}, {}) }) { activity ->
            waitText("同步日志")
            rule.onNodeWithContentDescription(activity.getString(R.string.console_directory)).performClick()
            rule.onNodeWithText("Done 12").performClick()
            capture("terminal-night.png", dialog = true)
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("task-10")
            rule.onNode(hasText("归档10") and hasAnyAncestor(isDialog())).performClick()
            waitText("等待输入")
            rule.onNodeWithText("Edit and run again").assertDoesNotExist()
            rule.onNodeWithText("Remove").assertIsDisplayed()
            assertEquals(0, bridge.starts)
        }
    }

    private class TestTerminal : TerminalBridge {
        var finished = false
        var defaultDirectory = ""
        @Volatile var starts = 0
        @Volatile var lastLabel: String? = null
        private val created = java.util.concurrent.CopyOnWriteArrayList<TerminalSessionInfo>()
        var extra = false
        @Volatile var lastInput: Triple<String, String, Boolean>? = null
        @Volatile var request: TerminalExecRequest? = null
        @Volatile var stopped: String? = null
        @Volatile var received = "等待输入"
        override suspend fun startSession(request: TerminalExecRequest, label: String?): TerminalSessionInfo {
            this.request = request
            lastLabel = label
            val info = terminalSessionInfo(if (starts == 0) "mine" else "next", label, request.mode,
                workingDirectory = request.workingDirectory ?: defaultDirectory, running = !finished)
            created += info
            starts++
            return info
        }
        override suspend fun listSessions() = buildList {
            add(terminalSessionInfo("other", "同步日志"))
            if (extra) {
                add(terminalSessionInfo("web", "网页预览", workingDirectory = "/workspace/Preview"))
                repeat(12) { add(terminalSessionInfo("task-$it", "归档$it", workingDirectory = "/home/Repo",
                    running = false, exitCode = 0)) }
            }
            addAll(created.filterNot { it.sessionId == stopped })
        }
        override suspend fun readSessionOutput(sessionId: String, offset: Long, maxChars: Int) =
            if (sessionId == "web") terminalOutputChunk(sessionId, "服务已启动", 5, running = true)
            else if (sessionId == "next") terminalOutputChunk(sessionId, "第二次输出", 5, running = false)
            else terminalOutputChunk(sessionId, received, received.length.toLong(), running = true)
        override suspend fun writeSessionInput(sessionId: String, input: String, appendNewline: Boolean) {
            lastInput = Triple(sessionId, input, appendNewline)
            if (sessionId == "web" && !appendNewline) return
            check(sessionId == "mine" && appendNewline)
            received = input
        }
        override suspend fun stopSession(sessionId: String): Boolean { stopped = sessionId; return true }
        override suspend fun stopAllSessions(): Int = error("Unexpected global stop")
        override suspend fun linuxEnvironment(): LinuxEnvironmentInfo = error("Unexpected environment access")
        override suspend fun exec(request: TerminalExecRequest): TerminalExecResult = error("Unexpected foreground command")
    }
}
