package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.subagent.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import kotlinx.coroutines.flow.MutableStateFlow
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
class SubagentBoardReceiptTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val preview = Subtask("检查", childId = "child", stage = TaskStage.PAUSED, readonly = true,
        output = "摘要", reason = "预算", reasonTruncated = true)
    private val saved = preview.copy(prompt = "other", readonly = false, steps = 9,
        reason = "预算不足", reasonTruncated = false)

    @Test fun onlyCompleteUnclippedAnswersCanBeLessonSources() {
        val answer = Subtask("任务要求", childId = "child-1", stage = TaskStage.COMPLETED, output = "可核对的结果")
        for (stage in TaskStage.entries) assertEquals(stage == TaskStage.COMPLETED, answer.copy(stage = stage).canExtractLesson())
        for (other in listOf(answer.copy(outputTruncated = true), answer.copy(output = " ", reason = "有原因"),
            answer.copy(childId = ""), answer.copy(childId = "not a child"), answer.copy(childId = "x".repeat(97)))) {
            assertFalse(other.canExtractLesson())
        }
        val short = answer.copy(output = "可核对", outputTruncated = true)
        assertFalse(short.withReceiptOutput(answer.copy(childId = "another")).canExtractLesson())
        assertFalse(short.withReceiptOutput(answer.copy(output = "前缀不同")).canExtractLesson())
        assertTrue(short.withReceiptOutput(answer).canExtractLesson())
    }

    @Test fun childLessonNeedsAReviewedExcerptAndCannotFollowAnotherSourceOrProject() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val row = Subtask("提示不要保存", stage = TaskStage.COMPLETED, output = "短结果", childId = "child-1")
            val current = MutableStateFlow(mapOf("batch" to listOf(row)))
            val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> error("no receipt reads") }, board = { current })
            val group = SessionGroup("one", "项目甲", 0, 1L, "原有指令")
            var target by mutableStateOf<SessionGroup?>(group)
            val writes = mutableListOf<Triple<String, SessionGroup, String>>()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", emptyMap(), reports, null, project = target,
                    saveLesson = { session, project, note -> writes.add(Triple(session, project, note)) }) {} }
            } })
            val add = rule.onNodeWithText(activity.getString(R.string.lesson_add))
            val save = rule.onNodeWithText(activity.getString(R.string.lesson_confirm))
            fun settle() { rule.mainClock.advanceTimeBy(900); rule.waitForIdle() }
            settle()
            add.assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.subagents_child_tasks)).performScrollTo().performClick()
            settle()
            fun open() {
                add.performScrollTo().performClick()
                settle()
                rule.onNodeWithText(activity.getString(R.string.lesson_task_excerpt, 1)).assertExists()
                save.assertIsNotEnabled()
                rule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("核实后的经验")
                save.assertIsEnabled()
            }
            open()
            rule.runOnIdle { target = group.copy(createdAt = 2L) }
            settle()
            save.assertDoesNotExist()
            open()
            rule.runOnIdle { current.value = mapOf("batch" to listOf(row.copy(output = "已更新"))) }
            settle()
            save.assertDoesNotExist()
            rule.runOnIdle { current.value = mapOf("batch" to listOf(row.copy(outputTruncated = true))) }
            settle()
            add.assertDoesNotExist()
            rule.runOnIdle { current.value = mapOf("batch" to listOf(row, row.copy(stage = TaskStage.RUNNING))) }
            settle()
            add.assertDoesNotExist()
            rule.runOnIdle { target = null; current.value = mapOf("batch" to listOf(row)) }
            settle()
            add.assertDoesNotExist()
            rule.runOnIdle { target = group }
            settle()
            open()
            assertTrue(writes.isEmpty())
            save.performClick()
            rule.runOnIdle { assertEquals(listOf(Triple("s", group, "核实后的经验")), writes) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun reasonExtensionPreservesMonitorMetadataAndReceiptPreviewLimit() {
        assertEquals(preview.copy(reason = saved.reason, reasonTruncated = false), preview.withReceiptOutput(saved))
        val both = preview.copy(outputTruncated = true)
        val longer = saved.copy(output = "摘要正文", reasonTruncated = true)
        assertEquals(preview.copy(output = longer.output, reason = longer.reason), both.withReceiptOutput(longer))
        assertSame(both, both.withReceiptOutput(longer.copy(reason = "其他原因")))
        assertSame(both, both.withReceiptOutput(longer.copy(output = "其他正文")))
        for (other in listOf(null, saved.copy(reason = "预算"), saved.copy(reason = "其他原因"),
            saved.copy(output = "摘要正文"), saved.copy(stage = TaskStage.FAILED), saved.copy(childId = "other"))) {
            assertSame(preview, preview.withReceiptOutput(other))
        }
        assertFalse(preview.copy(stage = TaskStage.COMPLETED).hasResultPreview)
        assertFalse(preview.copy(stage = TaskStage.RUNNING).hasResultPreview)
    }

    @Test fun earlierResultsStayCollapsedUntilTheirBatchIsOpened() {
        val id = java.util.UUID.randomUUID().toString()
        val definition = FrozenDefinition(BUILTIN_SUBAGENT_KEY, "host_subagent_run", "delegate", "test", "{}",
            Risk.READ, Source.FIRST_PARTY, "host", "1", 1, true, null, false, null)
        val args = """{"prompt":"归档任务"}"""
        val input = InvocationInput(BindingValue("openai", "request", null, 0, "wire", id), "chain", "s",
            "run", "step", 0, args, definition, false, Risk.READ)
        val payload = """{"results":[{"status":"COMPLETED","sessionId":"child","output":"归档正文"}]}"""
        val result = LogicalResult(Status.SUCCEEDED, Effect.APPLIED, "[structured JSON]\n$payload", false)
        val record = InvocationRecord(1, 1, input, definition.digest, Status.SUCCEEDED, Risk.READ, args,
            null, emptyList(), null, result, emptyList(), null, false, false)
        val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> error("inline only") },
            board = { MutableStateFlow(emptyMap()) })
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", mapOf(record.callId to record), reports, null,
                    project = SessionGroup("id", "项目甲", 0, 1L), saveLesson = { _, _, _ -> error("no automatic save") }) {} }
            } })
            val history = activity.getString(R.string.subagents_history)
            val receipt = activity.getString(R.string.subagents_receipt, record.callId.take(8))
            val title = "归档任务"
            fun await(label: String) = rule.waitUntil(5000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            await(history)
            rule.onNodeWithText(receipt).assertDoesNotExist()
            rule.onNodeWithText(history).performClick()
            rule.onNodeWithText(receipt).assertIsDisplayed().performClick()
            await(title)
            rule.onNodeWithText(history).performClick()
            rule.onNodeWithText(title).assertDoesNotExist()
            rule.onNodeWithText(history).performClick()
            rule.onNodeWithText(receipt).assertIsDisplayed()
            rule.onNodeWithText(title).assertDoesNotExist()
            rule.onNodeWithText(receipt).performClick()
            await(title)
            rule.onNodeWithText(activity.getString(R.string.subagents_child_tasks)).performScrollTo().performClick()
            await(activity.getString(R.string.lesson_add))
            rule.onNodeWithText("归档正文").assertExists()
            rule.onNodeWithText(activity.getString(R.string.lesson_confirm)).assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun reasonOnlyLoadsOnDemandAndRejectsWrongIndexOrBatchSize() {
        val id = java.util.UUID.randomUUID().toString()
        val definition = FrozenDefinition(BUILTIN_SUBAGENT_KEY, "host_subagent_run", "delegate", "test", "{}",
            Risk.READ, Source.FIRST_PARTY, "host", "1", 1, true, null, false, null)
        val args = """{"tasks":[{"prompt":"检查"},{"prompt":"核查"}]}"""
        val input = InvocationInput(BindingValue("openai", "request", null, 0, "wire", id), "chain", "s",
            "run", "step", 0, args, definition, false, Risk.READ)
        val match = """{"status":"PAUSED","sessionId":"child","output":"摘要","reason":"预算不足"}"""
        val other = """{"status":"COMPLETED","sessionId":"other"}"""
        val payload = """{"results":[$match,$other]}"""
        val result = LogicalResult(Status.SUCCEEDED, Effect.APPLIED, "[structured JSON]\n$payload", false)
        var record by mutableStateOf(InvocationRecord(2, 1, input, definition.digest, Status.SUCCEEDED, Risk.READ, args,
            null, emptyList(), null, result, emptyList(), null, false, false))
        val second = Subtask("核查", childId = "other", stage = TaskStage.COMPLETED)
        val current = MutableStateFlow(mapOf(id to listOf(preview, second)))
        val reports = SubagentReports({ _, _ -> error("not a card") }, { _, _ -> error("inline only") }, board = { current })
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { SubagentBoard("s", mapOf(record.callId to record), reports, null) {} }
            } })
            fun await(label: String) = rule.waitUntil(5000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            val toggle = "查看已保存的回执"
            val unavailable = "未找到匹配的完整结果，仍显示预览。"
            await(toggle)
            rule.mainClock.advanceTimeBy(900)
            rule.onNodeWithText(preview.reason).assertExists()
            rule.onNodeWithText(toggle).performClick()
            await(saved.reason)
            rule.runOnIdle { current.value = mapOf(id to listOf(preview)) }
            await(unavailable)
            rule.onNodeWithText(saved.reason).assertDoesNotExist()
            rule.runOnIdle { current.value = mapOf(id to listOf(preview, second)) }
            await(saved.reason)
            rule.runOnIdle {
                record = record.copy(revision = 2, result = result.copy(text = result.text.replace("$match,$other", "$other,$match")))
            }
            await(unavailable)
            rule.onNodeWithText(saved.reason).assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
