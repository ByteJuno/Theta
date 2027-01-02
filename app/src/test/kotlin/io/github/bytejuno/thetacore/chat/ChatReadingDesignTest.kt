package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.plugin.DataPersona
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.ExternalSessionGroup
import io.github.bytejuno.thetacore.sdk.ExternalSessionItem
import io.github.bytejuno.thetacore.ui.theme.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatReadingDesignTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun taskTrailSeparatesDatesAndKeepsEachPhase() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val today = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val root = TaskCheckpoint("ci", "build", "run", "检查夜间构建与测试结果", WakeupTaskPhase.WAITING, today - 600000)
            val child = root.copy(watch = "test", label = "检查单元测试日志", phase = WakeupTaskPhase.READY, time = today + 60000)
            val trail = listOf(root, child, child.copy(phase = WakeupTaskPhase.CONTINUING, time = today + 120000),
                child.copy(phase = WakeupTaskPhase.FAILED, time = today + 180000))
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.4f)) {
                    ThetaTheme(systemDark = false) {
                        Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.padding(16.dp)) { TaskTrailRows(trail) }
                        }
                    }
                }
            } })
            rule.onNodeWithText(activity.getString(R.string.task_date_yesterday)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.task_date_today)).assertIsDisplayed()
            rule.onNodeWithText(child.label).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.task_continuing)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.task_failed)).assertIsDisplayed()
            System.getenv("THETA_UI_EVIDENCE")?.let { directory ->
                File(directory, "chat-task-trail.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-mdpi")
    fun readingWithBackgroundMonitor() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val watch = SessionWakeupSummary(
                "ci", SessionWakeupKind.CONDITION_WATCH, "Theta · Android CI", null, null, 1,
                intervalSeconds = 20, checkCount = 4, lastCheckedAtMs = System.currentTimeMillis() - 12_000,
                createdAtMs = System.currentTimeMillis() - 84_000,
            )
            val catalog = ProviderCatalog(listOf(ConfiguredProvider(ProviderConnection("local", "Local", "https://example.invalid"),
                listOf(EnabledModel("Atlas")))), ModelBindings(ModelRef("local", "Atlas")))
            val chat = ChatState(loading = false, sessionId = "ci", messages = listOf(
                message(Role.USER, textPart("帮我盯一下这次构建，结束后告诉我结果。")),
                message(Role.ASSISTANT, reasoningPart("核对构建分支和检查频率", null),
                    textPart("已开始监控 **Android CI**，每 20 秒检查一次。\n\n" +
                        "### 当前进度\n\n- 单元测试已通过\n- 正在打包 `app-debug.apk`\n\n你可以切换到其他会话，构建结束后我会在这里回复。")),
            )).withSessionWatches(mapOf("ci" to listOf(watch)))
            var state by mutableStateOf(chat)
            val callbacks = actions().copy(cancelWakeup = { id ->
                assertEquals("ci", id)
                state = state.withSessionWatches(emptyMap())
            })
            view.setContent {
                ThetaTheme(systemDark = false) {
                    CompositionLocalProvider(LocalEnableBlur provides false) {
                        DefaultChatSurface(ChatUiSnapshot(state, ModelSelectionState(catalog), ChatApprovalSettings(),
                            ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0), callbacks)
                    }
                }
            }
            rule.waitUntil(5000) { rule.onAllNodesWithText("当前进度").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Theta · Android CI").assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_send)).assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_stop)).assertDoesNotExist()
            System.getenv("THETA_UI_EVIDENCE")?.let { directory ->
                File(directory, "chat-monitor.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.onNodeWithTag(ChatWaitingUiKeys.CANCEL).performClick()
            rule.onNodeWithTag(ChatWaitingUiKeys.BANNER).assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "zh-rCN-w390dp-h844dp-mdpi")
    fun chineseMarkdownLayout() = markdownLayout(false, 1f)

    @Test @Config(qualifiers = "zh-rCN-w360dp-h960dp-mdpi")
    fun largeDarkMarkdownLayout() = markdownLayout(true, 1.5f)

    @Test fun deepBulletsStayBesideTheFirstLine() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { Column { MarkdownText("- One\n  - Two\n    - Three\n      - Four\n        - Five") } }
            } })
            rule.waitUntil(5000) { rule.onAllNodesWithText("Five").fetchSemanticsNodes().isNotEmpty() }
            fun bounds(text: String) = rule.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val third = bounds("Three")
            val fourth = bounds("Four")
            val fifth = bounds("Five")
            assertTrue(fifth.left > fourth.left)
            assertEquals(fourth.top - third.bottom, fifth.top - fourth.bottom, 1f)
        } finally { controller.pause().stop().destroy() }
    }

    private fun markdownLayout(dark: Boolean, scale: Float) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val source = """
                # 构建报告
                **全部测试通过**，可以安装 `app-debug.apk` 体验新版。

                ## 上线前检查
                9. 核对 **签名证书** 和应用版本。
                10. 检查深色模式，确认中文和 English 混排时也能正常换行。
                    - 打开设置，切换主题
                    - 返回对话，检查历史消息

                > 提示：在真机上复测通知权限。

                ### 验证结果
                | 项目 | 结果 | 耗时 |
                | --- | --- | ---: |
                | 单元测试 | 通过 | 18 秒 |
                | 安装包 | 已生成 | 42 秒 |

                ```kotlin
                val ready = tests.all { it.passed }
                ```
            """.trimIndent()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme(systemDark = dark) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                        Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.padding(16.dp)) { MarkdownText(source) }
                        }
                    }
                }
            } })
            rule.waitUntil(5000) { rule.onAllNodesWithText("构建报告").fetchSemanticsNodes().isNotEmpty() }
            fun textLayout(text: String): TextLayoutResult {
                val layouts = mutableListOf<TextLayoutResult>()
                rule.onNodeWithText(text).assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
                return layouts.single()
            }
            val first = textLayout("全部测试通过，可以安装 app-debug.apk 体验新版。")
            assertEquals(2, first.lineCount)
            assertTrue(first.getLineStart(1) <= first.layoutInput.text.length - 5)
            val quote = textLayout("提示：在真机上复测通知权限。")
            assertTrue(quote.getLineStart(quote.lineCount - 1) <= quote.layoutInput.text.length - 5)
            fun startOf(prefix: String) = rule.onNodeWithText(prefix, substring = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left
            assertEquals(startOf("核对"), startOf("检查深色模式"), 0.5f)
            assertTrue(startOf("打开设置") > startOf("核对"))
            assertEquals(1, textLayout("单元测试").lineCount)
            System.getenv("THETA_UI_EVIDENCE")?.let { directory ->
                File(directory, "markdown-$scale.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun englishLightReadingFlow() = exercise(false, false, 1f)
    @Test
    @Config(qualifiers = "zh-rCN-w360dp-h760dp-mdpi")
    fun inspectorSummarizesUnresolvedFailuresAndOpensHistoryOnlyOnDemand() =
        verifyInspectorTaskNavigation(UiStyle.HYPER, dark = false)

    @Test
    @Config(qualifiers = "zh-rCN-w360dp-h760dp-mdpi")
    fun materialInspectorKeepsTaskNavigationInDarkMode() =
        verifyInspectorTaskNavigation(UiStyle.MATERIAL3, dark = true)

    private fun verifyInspectorTaskNavigation(style: UiStyle, dark: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            kotlinx.coroutines.runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val now = System.currentTimeMillis()
            val waiting = TaskCheckpoint("s", "check", "build", "检查构建结果", WakeupTaskPhase.WAITING, now - 120000)
            val failed = waiting.copy(phase = WakeupTaskPhase.FAILED, time = now - 60000)
            val done = failed.copy(phase = WakeupTaskPhase.FINISHED, time = now)
            assertEquals(failed, latestTaskIssue(listOf(failed, done.copy(group = "other"))))
            assertNull(latestTaskIssue(listOf(failed, done)))
            val state = mutableStateOf(ChatState(loading = false, sessionId = "s"))
            val callbacks = actions().copy(openTerminal = {})
            activity.setContentView(ComposeView(activity).apply { setContent {
                val snapshot = ChatUiSnapshot(state.value, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(),
                    "", ChatDraftSnapshot("", emptyList(), null), 0)
                ThetaTheme(systemDark = dark) {
                    SessionInspector(snapshot, callbacks, goal = {}, board = {}, trail = rememberChatTrail("s"), docked = false) {}
                }
            } })
            fun label(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun capture(name: String, dialog: Boolean = false) {
                rule.mainClock.advanceTimeBy(800)
                rule.waitForIdle()
                System.getenv("THETA_UI_EVIDENCE")?.let { dir ->
                    File(dir, "inspector-$name-${style.name.lowercase()}.png").outputStream().use {
                        val node = if (dialog) rule.modalCaptureTarget() else rule.onRoot()
                        check(node.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                }
            }
            capture("trail")
            label(R.string.inspector_overview).performClick()
            capture("overview")
            label(R.string.inspector_tasks).performClick()
            capture("idle")
            label(R.string.task_center_history).assertDoesNotExist()
            label(R.string.inspector_no_tasks).assertDoesNotExist()
            label(R.string.subagents_board).assertIsDisplayed()
            rule.runOnIdle { state.value = state.value.copy(taskTrail = listOf(waiting, failed)) }
            capture("failed")
            label(R.string.task_waiting).assertDoesNotExist()
            label(R.string.task_history_title).assertDoesNotExist()
            label(R.string.task_failed).assertIsDisplayed().performClick()
            capture("history", dialog = true)
            label(R.string.task_waiting).assertIsDisplayed()
            rule.onNode(hasContentDescription(activity.getString(R.string.close)) and hasAnyAncestor(isDialog())).performClick()
            rule.mainClock.advanceTimeBy(800)
            rule.runOnIdle { state.value = state.value.copy(taskTrail = listOf(waiting, failed, done)) }
            label(R.string.task_failed).assertDoesNotExist()
            label(R.string.task_center_history).assertIsDisplayed().performClick()
            rule.mainClock.advanceTimeBy(800)
            label(R.string.task_finished).assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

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
                ThetaTheme { ChatNavigationHost(snapshot, callbacks) { _, _, _, _ ->
                    androidx.compose.material3.Text("Reading area", androidx.compose.ui.Modifier.fillMaxSize())
                } }
            } })
            rule.onNodeWithText("Reading area").performTouchInput { swipeLeft(startX = right - 12f, endX = centerX) }
            rule.onNodeWithText("Current project").assertIsDisplayed()
            rule.onNode(isDialog()).assertDoesNotExist()
            rule.onNodeWithText("Reading area").assertDoesNotExist()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_close)).performClick()
            rule.onNodeWithText("Reading area").assertIsDisplayed()
            rule.onNodeWithText("Reading area").performTouchInput { swipeLeft(startX = right - 12f, endX = centerX) }
            val trail = rule.onNodeWithText("Trail").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val overview = rule.onNodeWithText("Overview").assertIsDisplayed()
            assertTrue(trail.left < overview.fetchSemanticsNode().boundsInRoot.left)
            rule.onNodeWithText(activity.getString(R.string.chat_nav_empty_trail)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_nav_search_hint)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.chat_nav_qa_only)).assertDoesNotExist()
            overview.performClick()
            rule.onNodeWithText("No usage reported yet").assertExists()
            rule.onNodeWithText("Tasks").performClick()
            rule.onNodeWithText("No background task events in this conversation.").assertExists()
            rule.onNodeWithText("Tools").assertDoesNotExist()
            rule.onNodeWithContentDescription("Terminal").performClick()
            rule.waitForIdle()
            assertEquals(1, terminals)
            rule.onNodeWithText("Conversation details").assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
    private fun withDrawers(
        callbacks: ChatUiActions = actions(),
        content: @Composable () -> Unit = { androidx.compose.material3.Text("Page", Modifier.fillMaxSize()) },
        test: (ComponentActivity, MutableState<ChatState>) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val state = mutableStateOf(ChatState(loading = false, sessionId = "s", sessions = listOf(
                io.github.bytejuno.thetacore.agent.run.SessionPreview("s", "Alpha session"))))
            activity.setContentView(ComposeView(activity).apply { setContent {
                val page = ChatUiSnapshot(state.value, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(),
                    "", ChatDraftSnapshot("", emptyList(), null), 0)
                ThetaTheme { ChatNavigationHost(page, callbacks) { _, _, _, _ -> content() } }
            } })
            test(activity, state)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun phoneDrawersPushTheWholePageByTheRevealedWidth() {
        var pageX = 0f
        var pageWidth = 0
        withDrawers(content = {
            androidx.compose.material3.Text("Page", Modifier.fillMaxSize().onGloballyPositioned {
                pageX = it.positionInRoot().x
                pageWidth = it.size.width
            })
        }) { activity, _ ->
            val root = rule.onRoot()
            val details = rule.onNodeWithText(activity.getString(R.string.inspector_title))
            val sessions = rule.onNodeWithText(activity.getString(R.string.app_name))
            fun checkOffset(expected: Float) = rule.runOnIdle {
                assertEquals(expected, pageX, 1f)
                assertEquals(360, pageWidth)
            }
            checkOffset(0f)
            root.performTouchInput { down(Offset(260f, centerY)); moveBy(Offset(-185f, 0f)) }
            val rightPartial = details.fetchSemanticsNode().positionInRoot.x
            rule.runOnIdle { assertTrue(pageX in -185f..-140f) }
            val partialX = pageX
            root.performTouchInput { moveBy(Offset(-42f, 0f), 120L); advanceEventTime(120L); up() }
            val rightOpen = details.fetchSemanticsNode().positionInRoot.x
            checkOffset(-302f)
            assertEquals(rightOpen - rightPartial, pageX - partialX, 1f)
            root.performTouchInput { click(Offset(20f, centerY)) }
            checkOffset(0f)
            root.performTouchInput { down(Offset(75f, centerY)); moveBy(Offset(185f, 0f)) }
            val leftPartial = sessions.fetchSemanticsNode().positionInRoot.x
            checkOffset(-partialX)
            root.performTouchInput { moveBy(Offset(42f, 0f), 120L); advanceEventTime(120L); up() }
            val leftOpen = sessions.fetchSemanticsNode().positionInRoot.x
            checkOffset(302f)
            assertEquals(leftOpen - leftPartial, pageX + partialX, 1f)
            root.performTouchInput { click(Offset(340f, centerY)) }
            checkOffset(0f)
            // A short, fast fling settles by velocity, even below half the travel.
            root.performTouchInput { swipe(Offset(270f, centerY), Offset(155f, centerY), 100L) }
            checkOffset(-302f)
            root.performTouchInput { swipe(Offset(140f, centerY), Offset(255f, centerY), 100L) }
            checkOffset(0f)
            root.performTouchInput { swipe(Offset(80f, centerY), Offset(195f, centerY), 100L) }
            checkOffset(302f)
            root.performTouchInput { swipe(Offset(210f, centerY), Offset(95f, centerY), 100L) }
            checkOffset(0f)
        }
    }

    @Test fun drawersTrackTheFingerAndReverseWithoutCrossingThroughChat() = withDrawers { activity, state ->
        val root = rule.onRoot()
        val details = rule.onNodeWithText(activity.getString(R.string.inspector_title))
        val sessions = rule.onNodeWithText(activity.getString(R.string.app_name))
        val page = rule.onNodeWithText("Page")
        // Start well inside the reading area and check position before lifting the finger.
        root.performTouchInput { down(Offset(260f, centerY)); moveBy(Offset(-185f, 0f)) }
        val partial = details.fetchSemanticsNode().positionInRoot.x
        assertTrue("Expected a partial reveal, got $partial", partial in 165f..230f)
        sessions.assertDoesNotExist()
        root.performTouchInput { moveBy(Offset(250f, 0f)); up() }
        page.assertIsDisplayed()
        details.assertDoesNotExist()
        sessions.assertDoesNotExist()
        root.performTouchInput { swipeLeft() }
        assertTrue(details.assertIsDisplayed().fetchSemanticsNode().positionInRoot.x < partial - 80f)
        root.performTouchInput { click(Offset(20f, centerY)) }
        page.assertIsDisplayed()
        root.performTouchInput { down(Offset(75f, centerY)); moveBy(Offset(185f, 0f)) }
        val leftPartial = sessions.fetchSemanticsNode().positionInRoot.x
        assertTrue("Expected a partial left drawer, got $leftPartial", leftPartial < -30f)
        root.performTouchInput { moveBy(Offset(42f, 0f)); up() }
        assertTrue(sessions.assertIsDisplayed().fetchSemanticsNode().positionInRoot.x > leftPartial + 80f)
        root.performTouchInput { swipeLeft() }
        page.assertIsDisplayed()
        details.assertDoesNotExist()
        root.performTouchInput { swipeLeft() }
        details.assertIsDisplayed()
        rule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        page.assertIsDisplayed()
        rule.runOnIdle { state.value = state.value.copy(sessionId = null) }
        root.performTouchInput { swipeLeft() }
        page.assertIsDisplayed()
        details.assertDoesNotExist()
    }

    @Test fun horizontalMarkdownScrollAndVerticalDragsDoNotOpenDrawers() = withDrawers(content = {
        Column(Modifier.fillMaxSize()) {
            MarkdownText("| First | Second | Third | Fourth | Fifth | Sixth | Seventh |\n" +
                "|---|---|---|---|---|---|---|\n| apple | pear | peach | plum | lime | mango | banana |\n\n" +
                "```kt\n" + "val greeting = hello; ".repeat(20) + "\n```")
        }
    }) { activity, _ ->
        val axis = SemanticsProperties.HorizontalScrollAxisRange
        val scrollers = rule.onAllNodes(SemanticsMatcher.keyIsDefined(axis), useUnmergedTree = true)
        rule.waitUntil(5000) { scrollers.fetchSemanticsNodes().size == 2 }
        for (index in 0..1) {
            val range = scrollers[index].fetchSemanticsNode().config[axis]
            scrollers[index].performTouchInput { swipeLeft() }
            assertTrue(range.value() > 0f)
            rule.onNodeWithText(activity.getString(R.string.inspector_title)).assertDoesNotExist()
            scrollers[index].performTouchInput { swipeRight() }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_drawer_new_chat)).assertDoesNotExist()
        }
        rule.onRoot().performTouchInput { swipe(Offset(310f, 510f), Offset(280f, 110f), 300) }
        rule.onNodeWithText(activity.getString(R.string.inspector_title)).assertDoesNotExist()
    }

    @Test fun inspectorRoutesProjectsArchivesAndGoalsWithoutCoveringTheDestination() {
        val project = SessionGroup("g", "Project", 0, 0, workingDirectory = "/project")
        var opened: SessionGroup? = null
        var workspaces = 0
        var terminal: SessionGroup? = null
        val callbacks = actions().copy(openProjectTerminal = { terminal = it }, openProjectFiles = { opened = it }, workspace = { workspaces++ }, saveGoal = {})
        withDrawers(callbacks) { activity, state ->
            fun label(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun reveal() = rule.onRoot().performTouchInput { swipeLeft() }
            rule.runOnIdle { state.value = state.value.copy(currentGroup = project) }
            reveal()
            rule.onNodeWithContentDescription(activity.getString(R.string.inspector_terminal)).performClick()
            assertEquals(project, terminal)
            reveal()
            label(R.string.inspector_overview).performClick()
            label(R.string.chat_reply_archive).assertDoesNotExist()
            label(R.string.project_files).performClick()
            rule.onNodeWithText("Page").assertIsDisplayed()
            assertEquals(project, opened)
            rule.runOnIdle { state.value = state.value.copy(currentGroup = null, olderJournal = 9L) }
            reveal()
            label(R.string.inspector_overview).performClick()
            label(R.string.chat_reply_archive).performClick()
            label(R.string.chat_reply_archive_notice).assertIsDisplayed()
            rule.runOnIdle { state.value = state.value.copy(olderJournal = null) }
            label(R.string.drawer_workspace).performClick()
            rule.onNodeWithText("Page").assertIsDisplayed()
            assertEquals(1, workspaces)
            reveal()
            label(R.string.inspector_tasks).performClick()
            label(R.string.goal_title).performClick()
            label(R.string.inspector_title).assertDoesNotExist()
            label(R.string.goal_new).assertIsDisplayed()
        }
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
            val summary = rule.onNodeWithText(activity.getString(R.string.timeline_tools, 2))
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
            rule.onNodeWithText("HAPI").assertIsDisplayed()
            rule.onNodeWithText("osaka-lab").assertDoesNotExist()
            rule.waitUntil(5000) {
                rule.onAllNodesWithText("1").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("HAPI").performClick()
            rule.onNodeWithText(activity.getString(R.string.external_sessions_refresh)).assertIsDisplayed()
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
            val style = if (hyper) UiStyle.HYPER else UiStyle.MATERIAL3
            kotlinx.coroutines.runBlocking { themePreferenceStore(activity).setUiStyle(style) }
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
            var renderedStyle: UiStyle? = null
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
                        // Robolectric's API 33 software renderer cannot compile Miuix's progressive blur shader.
                        CompositionLocalProvider(LocalEnableBlur provides false) {
                            DefaultChatSurface(ChatUiSnapshot(state, ModelSelectionState(catalog), ChatApprovalSettings(), persona,
                                "", ChatDraftSnapshot(draft, emptyList(), null), 0), actions)
                        }
                    }
                }
            }
            rule.waitUntil(5000) { renderedStyle == style }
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
            rule.waitUntil(5000) { rule.onAllNodes(hasText("**", substring = true)).fetchSemanticsNodes().isEmpty() }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_controls_copy)).assertDoesNotExist()
            capture("running")
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_stop)).assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals(1, stopped); state = state.copy(active = false) }
            rule.onNode(hasText(activity.getString(R.string.app_name)) and hasClickAction()).performClick()
            rule.onNodeWithText(if (zh) "写作助手" else "Writer").assertIsDisplayed().performClick()
            val inChoiceGroup = hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
            rule.onNode(isSelected() and hasText(if (zh) "写作助手" else "Writer")).assertIsDisplayed().assert(inChoiceGroup)
            rule.onNodeWithText("Nova").assertDoesNotExist()
            capture("identity", rule.modalCaptureTarget())
            rule.onNode(hasContentDescription(activity.getString(R.string.close)) and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(5000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_composer_model, "Atlas")).performClick()
            capture("picker", rule.modalCaptureTarget())
            rule.onNodeWithText("Nova").assert(inChoiceGroup).performScrollTo().assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals(ModelRef("local", "Nova"), model) }
            // The header keeps the identity; the composer reflects the selected model.
            rule.waitUntil(5000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_new)).performClick()
            if (hyper) {
                val greetings = (0..23).map { activity.getString(homeGreeting(it)) }.distinct()
                val greeting = greetings.map { hasText(it) }.reduce { a, b -> a or b }
                rule.onNode(greeting).assertIsDisplayed()
                rule.onNodeWithText(activity.getString(R.string.reading_prompts)).assertIsDisplayed().performClick()
                rule.onNodeWithText(activity.getString(R.string.chat_welcome_card_1_title)).assertIsDisplayed()
                rule.onNodeWithText(activity.getString(R.string.reading_prompts)).performClick()
            } else {
                rule.onNodeWithText(activity.getString(R.string.reading_welcome)).assertIsDisplayed()
            }
            capture("welcome")
        } finally { controller.pause().stop().destroy() }
    }
}
