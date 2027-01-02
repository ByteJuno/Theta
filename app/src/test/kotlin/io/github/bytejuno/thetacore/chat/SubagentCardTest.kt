package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.subagent.*
import io.github.bytejuno.thetacore.ui.theme.*
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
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
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubagentCardTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val tasks = listOf(
        Subtask("查找本周更新的来源", "Standard", TaskStage.RUNNING, steps = 3, limit = 16,
            tools = 2, currentTool = "host/web_search", tokens = 1420),
        Subtask("整理时间线", "Compact", TaskStage.COMPLETED, steps = 2, tokens = 389, output = "已按发布时间整理好 5 条更新。"),
        Subtask("核对版本说明", "Standard", TaskStage.FAILED, steps = 1, reason = "页面暂时无法打开"),
        Subtask("检查日期", "Compact", TaskStage.RUNNING, steps = 1, limit = 16),
    ) + (5..64).map { Subtask("整理第 $it 期周报", "Compact") }
    private val live = MutableStateFlow(tasks)
    private val definition = FrozenDefinition(BUILTIN_SUBAGENT_KEY, "host_subagent_run", "delegate", "test", "{}",
        Risk.READ, Source.FIRST_PARTY, "host", "1", 1, true, null, false, null)
    private val args = """{"tasks":[{"prompt":"写一首诗"},{"prompt":"译成英文"}]}"""
    private val id = java.util.UUID.randomUUID().toString()
    private val input = InvocationInput(BindingValue("openai", "request", null, 0, "wire", id), "chain", "s",
        "run", "step", 0, args, definition, false, Risk.READ)
    private val record = mutableStateOf(InvocationRecord(2, 1, input, definition.digest, Status.RUNNING, Risk.READ, args,
        null, emptyList(), null, null, emptyList(), null, false, false))
    private fun done(): InvocationRecord {
        val payload = """{"results":[{"status":"COMPLETED","output":"山间月","steps":1},{"status":"PAUSED","reason":"budget","steps":4}]}"""
        return record.value.copy(state = Status.SUCCEEDED, revision = 2, result = LogicalResult(Status.SUCCEEDED,
            Effect.APPLIED, "[structured JSON]\n$payload\nignored summary", false))
    }
    private fun show(style: UiStyle = UiStyle.HYPER, scale: Float = 1f, body: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val reports = SubagentReports({ session, call ->
                check(session == "s" && call == id); live
            }, { _, _ -> error("compact results should not read blobs") })
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) { SubagentCard("Batch", record.value, null, reports) }
                }
            } })
            settle()
            text("Batch").performClick()
            settle()
            body()
        } finally { controller.pause().stop().destroy() }
    }
    private fun settle() { rule.mainClock.advanceTimeBy(900); rule.waitForIdle() }
    private fun text(label: String) = rule.onNodeWithText(label)
    private fun capture(name: String) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "subagents-$name.png").outputStream().use {
            check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun liveQueueKeepsIndicesSearchesAndFiltersFailedSiblings() = show {
        text("子任务进度").assertIsDisplayed()
        text("查找本周更新的来源").assertIsDisplayed()
        capture("progress")
        text("需关注 1").performClick()
        settle()
        text("页面暂时无法打开").assertIsDisplayed()
        text("任务 3").assertIsDisplayed()
        text("整理时间线").assertDoesNotExist()
        capture("issues")
        text("全部 64").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("64 期")
        settle()
        text("任务 64").assertIsDisplayed()
        text("排队中").assertIsDisplayed()
        live.value = tasks.dropLast(1) + tasks.last().copy(stage = TaskStage.RUNNING, steps = 1)
        settle()
        text("执行中").assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭").performClick()
        settle()
        text("子任务进度").assertDoesNotExist()
    }

    @Test fun smallBatchSearchesPastThePreviewAndKeepsOriginalNumbersUnderFilters() {
        live.value = listOf(tasks.first(), tasks[1].copy(output = "其他结果 Needle"),
            tasks[2].copy(output = "长结果".repeat(200) + "Needle"))
        show {
            text("需关注 1").performClick()
            settle()
            rule.onNode(hasSetTextAction()).performTextReplacement(" needle ")
            settle()
            text("任务 3").assertIsDisplayed()
            text("任务 2").assertDoesNotExist()
            rule.onNode(hasSetTextAction()).performTextReplacement("不存在的结果")
            settle()
            text("任务 3").assertDoesNotExist()
        }
    }

    @Test fun longSearchFollowsLatestQueryFilterAndLiveSourceWithoutRenumbering() {
        val large = "长结果".repeat(90_000)
        val first = tasks[1].copy(output = large + "first-only")
        val second = tasks[2].copy(output = large + "second-only")
        live.value = listOf(first, second)
        show(UiStyle.MATERIAL3) {
            fun await(label: String) = rule.waitUntil(5000) {
                rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
            val field = rule.onNode(hasSetTextAction())
            field.performTextReplacement("first-only")
            field.performTextReplacement("  SECOND-only ")
            await("核对版本说明")
            settle()
            text("任务 2").assertIsDisplayed()
            text("任务 1").assertDoesNotExist()
            text("需关注 1").performClick()
            settle()
            text("任务 2").assertIsDisplayed()
            live.value = listOf(second.copy(steps = 8), first)
            await("第 8 步")
            text("任务 1").assertIsDisplayed()
            text("任务 2").assertDoesNotExist()
            field.performTextReplacement("no-such-result")
            await("没有匹配的任务")
            field.performTextClearance()
            settle()
            text("没有匹配的任务").assertDoesNotExist()
            text("任务 1").assertIsDisplayed()
            text("任务 2").assertDoesNotExist()
        }
    }

    @Test fun shrinkingBatchKeepsSearchUntilTheQueryIsCleared() = show {
        rule.onNode(hasSetTextAction()).performTextReplacement("64 期")
        settle()
        live.value = tasks.take(5)
        settle()
        text("任务 1").assertDoesNotExist()
        rule.onNode(hasSetTextAction()).performTextClearance()
        settle()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        text("任务 1").assertIsDisplayed()
    }

    @Test fun queuedChildShowsItsUpstreamNumberUntilItJoinsTheNormalQueue() {
        val child = Subtask("核对结果", waitingForTask = 1)
        live.value = listOf(tasks.first(), child)
        show {
            text("等待任务 1").assertIsDisplayed()
            text("排队中").assertDoesNotExist()
            live.value = listOf(tasks.first(), child.copy(waitingForTask = null))
            settle()
            text("等待任务 1").assertDoesNotExist()
            text("排队中").assertIsDisplayed()
        }
    }

    @Test fun skippedChildShowsTheDirectCauseWithoutReplacingAnOrdinaryFailure() {
        val block = DependencyBlock(1, io.github.bytejuno.thetacore.sdk.SubagentStatus.PAUSED)
        val child = Subtask("核对结果", stage = TaskStage.FAILED, reason = block.reason, blockedBy = block)
        live.value = listOf(Subtask("查找来源", stage = TaskStage.PAUSED), child)
        show {
            text("未启动").assertIsDisplayed()
            text("任务 1 已暂停，暂未提供所需结果。").assertIsDisplayed()
            text(block.reason).assertDoesNotExist()
            live.value = listOf(child.copy(blockedBy = null))
            settle()
            text("未启动").assertDoesNotExist()
            text(block.reason).assertIsDisplayed()
        }
    }

    @Test fun historyNeedsAConsistentEarlierTaskAndHostMarkerForSkippedLabels() = runBlocking<Unit> {
        val record = done()
        val result = requireNotNull(record.result)
        val payload = """{"results":[{"status":"CANCELLED"},{"status":"FAILED","steps":0,"sessionId":"","output":"","reason":"DEPENDENCY_NOT_COMPLETED #1: CANCELLED","activity":{"blockedByTask":1}}]}"""
        val dependencies = """{"tasks":[{"prompt":"a"},{"prompt":"b","depends_on":[1]}]}"""
        suspend fun decode(data: String, args: String = dependencies) = subagentHistory("s", record.copy(executionArgs = args, result = result.copy(
            text = "[structured JSON]\n$data")), null).last().blockedBy
        assertEquals(DependencyBlock(1, io.github.bytejuno.thetacore.sdk.SubagentStatus.CANCELLED), decode(payload))
        assertNull(decode(payload, this@SubagentCardTest.args))
        for (bad in listOf(payload.replace("\"blockedByTask\":1", ""), payload.replace("Task\":1", "Task\":2"),
            payload.replace("Task\":1", "Task\":\"1\""), payload.replace("steps\":0", "steps\":1"),
            payload.replaceFirst("CANCELLED", "COMPLETED"), payload.replace("#1: CANCELLED", "#1: PAUSED"))) {
            assertNull(decode(bad))
        }
    }

    @Test fun reasonPreviewIsLabeledOnlyWhileTruncated() {
        val row = tasks[2].copy(reasonTruncated = true)
        live.value = listOf(row)
        show {
            text("原因预览 · 内容已截短").assertIsDisplayed()
            text(row.reason).assertIsDisplayed()
            text("结果预览 · 内容已截短").assertDoesNotExist()
            live.value = listOf(row.copy(reasonTruncated = false))
            settle()
            text("原因预览 · 内容已截短").assertDoesNotExist()
            text(row.reason).assertIsDisplayed()
        }
    }

    @Test fun receiptPromptAndModelDoNotSplitEmojiWhenBounded() = runBlocking<Unit> {
        val original = done()
        val model = "m".repeat(159)
        for (n in listOf(8190, 8191)) {
            val prefix = "a".repeat(n)
            val args = """{"tasks":[{"prompt":"  ${prefix}😀  ","model_id":"${model}😀"},{"prompt":"other"}]}"""
            val row = subagentHistory("s", original.copy(executionArgs = args), null).first()
            assertEquals(if (n == 8190) prefix + "😀" else prefix, row.prompt)
            assertEquals(n == 8191, row.promptTruncated)
            assertEquals(model, row.model)
        }
    }

    @Test fun historyKeepsWholeEmojiAtTheReasonLimitAndFlagsOnlyOmittedText() = runBlocking<Unit> {
        val record = done()
        val result = requireNotNull(record.result)
        for (n in listOf(2046, 2047)) {
            val prefix = "a".repeat(n)
            val changed = record.copy(result = result.copy(text = result.text.replace("budget", prefix + "😀")))
            val row = subagentHistory("s", changed, null).last()
            assertEquals(n == 2047, row.reasonTruncated)
            assertEquals(if (n == 2046) prefix + "😀" else prefix, row.reason)
        }
    }

    @Test fun openSheetFollowsFinishedReceiptAndCanReopenWithNoRuntime() = show {
        record.value = done()
        live.value = emptyList()
        rule.waitUntil(5000) { rule.onAllNodesWithText("山间月").fetchSemanticsNodes().isNotEmpty() }
        settle()
        text("已暂停").assertIsDisplayed()
        text("写一首诗").assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭").performClick()
        settle()
        text("Batch").performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("山间月").fetchSemanticsNodes().isNotEmpty() }
        settle()
        text("原始记录").performScrollTo().performClick()
        text(args).performScrollTo().assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun narrowMaterialSheetAllowsLongResultExpansionAndScrolling() {
        live.value = listOf(Subtask("Check references", "Compact", TaskStage.COMPLETED,
            steps = 2, output = (1..28).joinToString("\n") { "Reference $it" }), Subtask("Schedule review"))
        show(UiStyle.MATERIAL3, 1.6f) {
            text("Show full result").performScrollTo().performClick()
            settle()
            text("Show less").assertDoesNotExist()
            text("Result").performScrollTo().assertIsDisplayed().assertHasClickAction()
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Schedule review"))
            text("Schedule review").assertIsDisplayed()
            capture("progress-large")
            rule.onNodeWithContentDescription("Close").assertIsDisplayed()
        }
    }

    @Test fun aForeignOrUnconfirmedReceiptCannotSupplyResults() = runBlocking {
        val done = done()
        val foreign = done.input.copy(definition = definition.copy(owner = "third.party"))
        for (row in listOf(done.copy(input = foreign), done.copy(recoveryPending = true),
            done.copy(result = done.result!!.copy(inconsistentRead = true)), done.copy(restartRequired = true))) {
            assertTrue(subagentHistory("s", row, null).isEmpty())
        }
        assertTrue(subagentHistory("other", done, null).isEmpty())
        assertEquals(listOf("写一首诗", "译成英文"), subagentHistory("s", done, null).map { it.prompt })
    }

    @Test fun boardExcludesManagementAndNeverDraftsUntrustedIdsOrActiveChildren() {
        assertTrue(done().isTaskReceipt("s"))
        assertFalse(done().isTaskReceipt("other"))
        assertFalse(done().copy(executionArgs = """{"action":"result"}""").isTaskReceipt("s"))
        assertFalse(done().copy(executionArgs = """{"background":true}""").isTaskReceipt("s"))
        val paused = Subtask("review", stage = TaskStage.PAUSED, childId = "child-1")
        assertTrue(paused.canDraftContinuation())
        assertFalse(paused.copy(stage = TaskStage.RUNNING).canDraftContinuation())
        for (bad in listOf("", "a".repeat(97), "id\nother", "../outside")) {
            assertFalse(paused.copy(childId = bad).canDraftContinuation())
        }
    }

    @Test fun oldReceiptsDoNotInferRestrictionsFromRequestedArguments() = runBlocking<Unit> {
        val old = done().copy(executionArgs = """{"readonly":true,"fork":true}""")
        assertTrue(subagentHistory("s", old, null).all { it.readonly == null && it.inheritedTurns == null })
        val result = requireNotNull(old.result)
        val metrics = """{"results":[{"status":"COMPLETED","activity":{"readonly":false,"inheritedTurns":0}},
            {"status":"COMPLETED","activity":{"readonly":"true","inheritedTurns":99}}]}""".replace("\n", "")
        val rows = subagentHistory("s", old.copy(result = result.copy(text = "[structured JSON]\n$metrics")), null)
        assertEquals(false, rows.first().readonly)
        assertEquals(0, rows.first().inheritedTurns)
        assertNull(rows.last().readonly)
        assertNull(rows.last().inheritedTurns)
    }

    @Test fun delegationOptionsAreOffByDefaultAndOnlyChangeTheReviewedDraft() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val drafts = mutableListOf<String>()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { DelegationDraft({ drafts.add(it) }) {} }
            } })
            settle()
            rule.onNode(hasSetTextAction()).performTextReplacement("检查 100%")
            text("加入草稿").performScrollTo().performClick()
            assertTrue(drafts.single().contains("fork=false"))
            assertFalse(drafts.single().contains("readonly=true"))
            text("并行分工").performScrollTo().performClick()
            text("请求只读").performScrollTo().performClick()
            text("继承历史问答").performScrollTo().performClick()
            assertEquals(1, drafts.size)
            text("加入草稿").performScrollTo().performClick()
            assertEquals(2, drafts.size)
            assertTrue(drafts.last().contains("readonly=true"))
            assertTrue(drafts.last().contains("fork=true"))
            assertTrue(drafts.last().contains("tasks"))
            assertTrue(drafts.last().endsWith("检查 100%"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun boardActionsInLightTheme() = checkBoard(UiStyle.HYPER, dark = false, "board")

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun boardActionsOnSmallDarkScreen() = checkBoard(UiStyle.MATERIAL3, dark = true, "board-dark", 1.6f)

    private fun checkBoard(style: UiStyle, dark: Boolean, name: String, scale: Float = 1f) {
        org.robolectric.RuntimeEnvironment.setFontScale(scale)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val current = MutableStateFlow(emptyMap<String, List<Subtask>>())
            val preferences = MutableStateFlow(SubagentPreferences(enabled = true))
            var settingsOpened = false
            var closed = false
            val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> null },
                board = { current }, preferences = preferences, settings = { settingsOpened = true },
                stop = { _, _, _ -> error("unexpected stop") }, sendLiveNote = { _, _, _, _ -> false })
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme(systemDark = dark) {
                    SubagentBoard("s", emptyMap(), reports, { error("no automatic draft") }) { closed = true }
                }
            } })
            settle()
            text("派发任务").assertIsDisplayed().assertHasClickAction()
            capture("$name-empty")
            text("派发任务").performClick()
            settle()
            text("加入草稿").assertIsNotEnabled()
            capture("$name-draft")
            rule.onNodeWithContentDescription("返回").performClick()
            settle()
            assertFalse(closed)
            current.value = mapOf("2d73a45f" to listOf(
                tasks.first().copy(childId = "report", liveNote = LiveNoteState.AVAILABLE), tasks[1], tasks[2]))
            settle()
            text("查找本周更新的来源").assertIsDisplayed()
            capture("$name-tasks")
            preferences.value = SubagentPreferences(enabled = false)
            current.value = emptyMap()
            settle()
            text("派发任务").assertDoesNotExist()
            capture("$name-disabled")
            text("子代理设置").performClick()
            assertTrue(closed && settingsOpened)
        } finally {
            controller.pause().stop().destroy()
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test fun boardButtonScopesCountsAndDelegationRequiresExplicitDraftAction() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val session = mutableStateOf("s")
            val current = MutableStateFlow(mapOf("call" to tasks.take(3)))
            val empty = MutableStateFlow(emptyMap<String, List<Subtask>>())
            val preferences = MutableStateFlow(SubagentPreferences(enabled = false))
            val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> null },
                board = { if (it == "s") current else empty }, preferences = preferences)
            val drafts = mutableListOf<String>()
            var accept = false
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme {
                    val callbacks = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
                        subagentReports = reports, appendQueueEdit = {
                            if (accept) drafts.add(it)
                            accept
                        })
                    val snapshot = ChatUiSnapshot(ChatState(loading = false, sessionId = session.value),
                        io.github.bytejuno.thetacore.provider.ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                        "", ChatDraftSnapshot("", emptyList(), null), 0)
                    ChatNavigationHost(snapshot, callbacks) { _, _, _, _ -> ChatTopBarActions(snapshot, callbacks) }
                }
            } })
            settle()
            val label = "多智能体工作台 · 最近 3 个任务，运行或等待中 1 个"
            rule.onNode(hasStateDescription(label)).assertIsDisplayed()
            session.value = "other"
            settle()
            rule.onNode(hasStateDescription(label)).assertDoesNotExist()
            rule.onNodeWithContentDescription("对话详情").performClick()
            settle()
            text("任务").performClick()
            settle()
            text("多智能体工作台").performClick()
            settle()
            text("对话详情").assertDoesNotExist()
            text("派发任务").assertDoesNotExist()
            preferences.value = SubagentPreferences(enabled = true)
            settle()
            text("派发任务").performClick()
            settle()
            text("加入草稿").assertIsDisplayed()
            text("并行分工").performClick()
            rule.onNode(hasSetTextAction()).performTextReplacement("查证 100%\n检查摘要")
            assertTrue(drafts.isEmpty())
            text("加入草稿").performScrollTo().performClick()
            settle()
            text("无法追加到草稿，请检查草稿长度或稍后再试。").performScrollTo().assertIsDisplayed()
            accept = true
            text("加入草稿").performScrollTo().performClick()
            assertTrue(drafts.single().contains("tasks"))
            assertTrue(drafts.single().endsWith("查证 100%\n检查摘要"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun receiptOnlyExtendsMatchingPreviewAndNeverReplacesLiveMetadata() {
        val preview = Subtask("original", childId = "child", stage = TaskStage.COMPLETED,
            output = "prefix", outputTruncated = true, readonly = true)
        val saved = Subtask("other", childId = "child", stage = TaskStage.COMPLETED, output = "prefix + tail")
        assertEquals(preview.copy(output = saved.output, outputTruncated = false), preview.withReceiptOutput(saved))
        for (other in listOf(null, saved.copy(childId = "other"), saved.copy(stage = TaskStage.PAUSED),
            saved.copy(output = "prefix"), saved.copy(output = "wrong prefix"), saved.copy(outputTruncated = true))) {
            assertSame(preview, preview.withReceiptOutput(other))
        }
        assertTrue(preview.copy(childId = "").withReceiptOutput(saved.copy(childId = "")).outputTruncated)
        assertTrue(preview.copy(stage = TaskStage.RUNNING).withReceiptOutput(saved.copy(stage = TaskStage.RUNNING)).outputTruncated)
    }

    @Test fun onlyTheSameFinishedTaskCanExtendItsPromptWithoutChangingTheMonitorIdentity() {
        val preview = Subtask("开头", childId = "child", stage = TaskStage.COMPLETED, promptTruncated = true,
            readonly = true, output = "answer")
        val saved = preview.copy(prompt = "开头和后文", promptTruncated = false, readonly = false)
        assertFalse(preview.hasResultPreview)
        assertTrue(preview.hasReceiptPreview)
        assertFalse(preview.copy(stage = TaskStage.RUNNING).hasReceiptPreview)
        assertFalse(preview.copy(childId = "").hasReceiptPreview)
        assertEquals(preview.copy(receiptPrompt = saved.prompt, promptTruncated = false), preview.withReceiptOutput(saved))
        assertEquals(preview.copy(receiptPrompt = saved.prompt), preview.withReceiptOutput(saved.copy(promptTruncated = true)))
        for (other in listOf(saved.copy(childId = "other"), saved.copy(prompt = "开头"), saved.copy(prompt = "另一条"),
            saved.copy(output = "changed"), saved.copy(stage = TaskStage.PAUSED))) assertSame(preview, preview.withReceiptOutput(other))
    }

    @Test fun boardCanOpenAndCollapseATruncatedPromptEvenWhenTheAnswerIsShort() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val preview = Subtask("写一", childId = "child", stage = TaskStage.COMPLETED, promptTruncated = true, output = "山间月")
            val current = MutableStateFlow(mapOf(id to listOf(preview, Subtask("检查", stage = TaskStage.PAUSED))))
            val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> error("inline only") }, board = { current })
            val saved = done()
            val result = requireNotNull(saved.result)
            val record = saved.copy(result = result.copy(text = result.text.replace("\"output\":", "\"sessionId\":\"child\",\"output\":")))
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", mapOf(record.callId to record), reports, null) {} }
            } })
            val toggle = "查看已保存的回执"
            val label = "任务要求预览 · 内容已截短"
            fun await(value: String) = rule.waitUntil(5000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
            await(toggle)
            settle()
            text(label).assertIsDisplayed()
            text("写一首诗").assertDoesNotExist()
            text(toggle).performClick()
            await("写一首诗")
            text(label).assertDoesNotExist()
            text("山间月").assertExists()
            text(toggle).performClick()
            text(label).assertExists()
            text("写一").assertExists()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun boardLoadsRecentResultsOnDemandAndFallsBackWhenReceiptChanges() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val preview = Subtask("核查", childId = "child", stage = TaskStage.COMPLETED, output = "山间", outputTruncated = true)
            val current = MutableStateFlow(mapOf(id to listOf(preview, Subtask("检查", stage = TaskStage.PAUSED))))
            val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> error("inline only") }, board = { current })
            val saved = done()
            val result = requireNotNull(saved.result)
            val matched = saved.copy(result = result.copy(text = result.text.replace("\"output\":", "\"sessionId\":\"child\",\"output\":")))
            var receipt by mutableStateOf(matched)
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", mapOf(receipt.callId to receipt), reports, null) {} }
            } })
            fun await(label: String) = rule.waitUntil(5000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            val toggle = "已保存的完整结果"
            await(toggle)
            settle()
            text("山间").assertExists()
            text("山间月").assertDoesNotExist()
            text(toggle).performClick()
            await("山间月")
            text("山间").assertDoesNotExist()
            text("核查").assertExists()
            text(toggle).performClick()
            text("山间").assertExists()
            text(toggle).performClick()
            await("山间月")
            rule.runOnIdle { receipt = saved.copy(revision = 3) }
            await("未找到匹配的完整结果，仍显示预览。")
            text("山间").assertExists()
            text("山间月").assertDoesNotExist()
            rule.runOnIdle { receipt = matched.copy(revision = 4, recoveryPending = true) }
            settle()
            text(toggle).assertDoesNotExist()
            text("山间").assertExists()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun runningTaskUsesSeparateLiveActionAndNeverClaimsDelivery() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val running = tasks.first().copy(liveNote = LiveNoteState.AVAILABLE)
            val current = MutableStateFlow(mapOf("batch" to listOf(running)))
            val notes = mutableListOf<String>()
            val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> null }, board = { current },
                sendNote = { _, _, _, _ -> error("not queued") },
                sendLiveNote = { session, call, number, note -> notes.add("$session/$call/$number/$note") })
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", emptyMap(), reports, null) {} }
            } })
            settle()
            text("补充给下一步").performScrollTo().performClick()
            rule.onNode(hasSetTextAction()).performTextReplacement("只核对日期")
            assertTrue(notes.isEmpty())
            text("发送给此任务").performScrollTo().performClick()
            assertEquals(listOf("s/batch/1/只核对日期"), notes)
            text("补充等待下一次模型请求。").assertExists()
            current.value = mapOf("batch" to listOf(running.copy(stage = TaskStage.COMPLETED, liveNote = LiveNoteState.DISCARDED)))
            settle()
            text("补充给下一步").assertDoesNotExist()
            text("任务结束前没有提交补充，已丢弃。").assertExists()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun boardSendsOnlyOnExplicitTapAndShowsTheQueuedReceipt() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val waiting = Subtask("核查", supplement = SupplementState.AVAILABLE)
            val current = MutableStateFlow(mapOf("batch" to listOf(tasks.first(), waiting)))
            val notes = mutableListOf<String>()
            val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> null }, board = { current },
                sendNote = { session, call, number, note -> notes.add("$session/$call/$number/$note") })
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", emptyMap(), reports, null) {} }
            } })
            settle()
            text("补充任务要求").performScrollTo().performClick()
            text("发送给此任务").assertIsNotEnabled()
            rule.onNode(hasSetTextAction()).performTextReplacement("核对日期")
            assertTrue(notes.isEmpty())
            text("发送给此任务").performScrollTo().performClick()
            assertEquals(listOf("s/batch/2/核对日期"), notes)
            text("补充已排队，等待任务启动。").assertExists()
            current.value = mapOf("batch" to listOf(tasks.first(), waiting.copy(stage = TaskStage.RUNNING,
                supplement = SupplementState.INCLUDED)))
            settle()
            text("补充任务要求").assertDoesNotExist()
            text("启动请求已包含补充，不代表任务已完成。").assertExists()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun finishedBoardDropsIdleCountersButKeepsIssueFiltering() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val current = MutableStateFlow(mapOf("batch" to tasks.take(3)))
            val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> null }, board = { current })
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", emptyMap(), reports, null) {} }
            } })
            settle()
            text("运行中 1 · 等待中 0").assertIsDisplayed()
            current.value = mapOf("batch" to tasks.slice(1..2))
            settle()
            text("运行中 0 · 等待中 0").assertDoesNotExist()
            text("需关注 1").performClick()
            settle()
            text("整理时间线").assertDoesNotExist()
            text("页面暂时无法打开").assertIsDisplayed()
            current.value = mapOf("batch" to listOf(tasks[1]))
            settle()
            text("需关注 1").assertDoesNotExist()
            text("运行中 0 · 等待中 0").assertDoesNotExist()
            text("整理时间线").assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun boardIssuesKeepOriginalNumbersAndClearWhenNoIssuesRemain() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val current = MutableStateFlow(mapOf("batch" to tasks.take(3), "ok" to listOf(Subtask("其他成功任务", stage = TaskStage.COMPLETED))))
            val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> error("no reads") },
                board = { current }, stop = { _, _, _ -> error("no action") })
            val receipts = mapOf(id to done())
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", receipts, reports, null) {} }
            } })
            settle()
            text("需关注 1").performClick()
            settle()
            text("任务 3").assertIsDisplayed()
            text("核对版本说明").assertIsDisplayed()
            text("任务 1").assertDoesNotExist()
            text("其他成功任务").assertDoesNotExist()
            text("本次对话的较早结果").assertDoesNotExist()
            current.value = mapOf("batch" to tasks.take(2))
            settle()
            text("需关注 1").assertDoesNotExist()
            text("查找本周更新的来源").assertIsDisplayed()
            current.value = mapOf("batch" to tasks.take(3))
            settle()
            text("查找本周更新的来源").assertIsDisplayed()
            text("需关注 1").performClick()
            settle()
            text("需关注 1").performClick()
            settle()
            text("查找本周更新的来源").assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun boardTargetsOriginalIndexAndAppendsOnlyAnExplicitFollowUp() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val completed = Subtask("汇总", stage = TaskStage.COMPLETED, output = "整理完成", childId = "child-1")
            val current = MutableStateFlow(mapOf("batch" to listOf(completed, Subtask("核查"))))
            var stopped: Triple<String, String, Int>? = null
            var draft = ""
            var closed = false
            val reports = SubagentReports({ _, _ -> error("not a single card") }, { _, _ -> null },
                stop = { session, call, index -> stopped = Triple(session, call, index); true },
                board = { session -> check(session == "s"); current })
            val receipts = mapOf(id to done())
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", receipts, reports, { draft = it; true }) { closed = true } }
            } })
            settle()
            text("多智能体工作台").assertIsDisplayed()
            text("整理完成").assertIsDisplayed()
            text("子会话已加载任务").performScrollTo().performClick()
            settle()
            text("核查").assertDoesNotExist()
            rule.onNodeWithContentDescription("返回").performClick()
            settle()
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("停止此任务"))
            text("停止此任务").performClick()
            assertEquals(Triple("s", "batch", 1), stopped)
            assertTrue(draft.isEmpty())
            current.value = emptyMap()
            val earlierResults = "本次对话的较早结果"
            rule.waitUntil(5000) { rule.onAllNodesWithText(earlierResults).fetchSemanticsNodes().isNotEmpty() }
            text("批次 ${id.take(8)}").assertDoesNotExist()
            text(earlierResults).performClick()
            rule.waitUntil(5000) { rule.onAllNodesWithText("批次 ${id.take(8)}").fetchSemanticsNodes().isNotEmpty() }
            settle()
            text("批次 ${id.take(8)}").performClick()
            rule.waitUntil(5000) { rule.onAllNodesWithText("山间月").fetchSemanticsNodes().isNotEmpty() }
            current.value = mapOf(id to listOf(completed))
            settle()
            text("山间月").assertDoesNotExist()
            text("子会话已加载任务").performScrollTo().performClick()
            settle()
            rule.onNode(hasSetTextAction()).performTextReplacement("补上来源")
            text("将续接请求加入草稿").performScrollTo().performClick()
            assertTrue(closed)
            assertTrue(draft.contains("resume_session_id=child-1"))
            assertTrue(draft.endsWith("补上来源"))
            assertFalse(draft.contains(completed.output))
        } finally { controller.pause().stop().destroy() }
    }
}
