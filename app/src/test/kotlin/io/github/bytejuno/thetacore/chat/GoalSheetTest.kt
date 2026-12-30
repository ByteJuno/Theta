package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.agent.run.ChatGoal
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.agent.run.GoalPlan
import io.github.bytejuno.thetacore.agent.run.GoalCheckpoint
import io.github.bytejuno.thetacore.chat.markdown.MarkdownParser
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h800dp-mdpi")
class GoalSheetTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun replyImportIsAnEditablePreviewUntilExplicitSave() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val goal = ChatGoal("验收", "通过", "进度", "记录", plan = requireNotNull(GoalPlan.parse("[x] 原任务")))
            val state = mutableStateOf(ChatState(loading = false, sessionId = "s", chatGoal = goal))
            val docs = mapOf(0 to MarkdownParser.parse("- [x] 构建\n  - [x] 测试"))
            val saved = mutableListOf<ChatGoal?>()
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { ReplyChecklist(state.value, docs) { saved += it } }
            } })
            val importChip = rule.onNodeWithText("导入任务清单 · 2 项")
            importChip.performClick()
            rule.onNodeWithText("任务清单 · 已完成 1 / 2").assertExists()
            rule.onNodeWithText("标记完成").assertDoesNotExist()
            rule.onNodeWithText("执行已保存目标").assertDoesNotExist()
            rule.onNodeWithContentDescription("关闭").performClick()
            rule.runOnIdle { assertEquals(0, saved.size) }
            importChip.performClick()
            rule.onNodeWithText("测试").performScrollTo().assertIsOff().performClick()
            rule.onNodeWithText("任务清单 · 已完成 2 / 2").assertExists()
            rule.onNodeWithText("保存并启用").performClick()
            rule.runOnIdle {
                assertEquals(goal.copy(plan = requireNotNull(GoalPlan.parse("[x] 原任务\n构建\n  [x] 测试"))), saved.single())
                state.value = state.value.copy(chatGoal = saved.single())
            }
            importChip.assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun interruptedRoundDoesNotOfferReplayAndContinuationRequiresConfirmation() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val point = GoalCheckpoint("event", "run", 2, setOf("one"), "p", "m", "key", 42L)
            val state = mutableStateOf(ChatState(loading = false, sessionId = "s", chatGoal = ChatGoal("目标", "测试"), interruptedGoal = point))
            val decisions = mutableListOf<Boolean>()
            controller.get().setContentView(ComposeView(controller.get()).apply { setContent {
                ThetaTheme { key(state.value) {
                    GoalSheet(state.value, {}, { error("fresh run") }, {}, { _, resume -> decisions += resume }) {}
                } }
            } })
            rule.waitForIdle()
            rule.onNodeWithText("从第 3 轮继续").assertDoesNotExist()
            rule.onNodeWithText("执行已保存目标").assertDoesNotExist()
            state.value = state.value.copy(goalCanResume = true, interruptedGoal = point.copy(answerRevision = 10))
            rule.waitForIdle()
            rule.onNodeWithText("从第 3 轮继续").performScrollTo().performClick()
            assertEquals(0, decisions.size)
            rule.onAllNodesWithText("继续目标").onLast().performClick()
            assertEquals(listOf(true), decisions)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun checklistCountsLeavesAndCannotChangeDuringExecution() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val plan = mutableStateOf(requireNotNull(GoalPlan.parse("构建\n  [x] 编译\n  测试\n发布")))
            val editable = mutableStateOf(true)
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { GoalTree(plan.value, editable.value) { plan.value = GoalPlan.toggle(plan.value, it) } }
            } })
            rule.onNodeWithText("任务清单 · 已完成 1 / 3").assertExists()
            rule.onNodeWithText("测试").performClick()
            rule.onNodeWithText("任务清单 · 已完成 2 / 3").assertExists()
            rule.onNodeWithText("构建").assertIsOn()
            rule.runOnIdle { editable.value = false }
            rule.onNodeWithText("发布").assertIsNotEnabled()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun inspectorUsesExistingDraftAndHidesSteeringWhenQueued() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val goal = ChatGoal("验收", "通过", plan = requireNotNull(GoalPlan.parse("构建\n  [x] 编译\n  测试")))
            val state = mutableStateOf(ChatState(loading = false, sessionId = "s", active = true, executionId = "run", chatGoal = goal))
            val notes = mutableListOf<String>()
            var closed = 0
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { InspectorGoalPlan(state.value, { notes.add(it) }) { closed++ } }
            } })
            rule.onNodeWithText("下一项：测试").assertExists()
            rule.onNodeWithText("任务清单 · 已完成 1 / 2").performClick()
            rule.onNodeWithText("编译").assertIsNotEnabled()
            rule.onNodeWithText("起草补充要求").performClick()
            rule.runOnIdle {
                assertEquals(listOf("关于「测试」，补充要求："), notes)
                assertEquals(1, closed)
                state.value = state.value.copy(queued = QueuedChatMessage("q", "s", "wait", emptyList(), emptyList(), null, "run", false))
            }
            rule.onNodeWithText("起草补充要求").assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun runRequiresConfirmationAndReviewNeedsIndependentEvidence() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val goal = ChatGoal("修复长任务", "构建通过")
            val state = mutableStateOf(ChatState(loading = false, sessionId = "s", chatGoal = goal))
            var launches = 0
            var stops = 0
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { key(state.value) {
                    GoalSheet(state.value, { error("unexpected save") }, { launches++ }, { stops++ }) {}
                } }
            } })
            rule.waitForIdle()
            rule.onNodeWithText("执行已保存目标").performClick()
            assertEquals(0, launches)
            rule.onNodeWithText("开始，最多 4 轮").performClick()
            assertEquals(1, launches)
            state.value = state.value.copy(active = true, goalRound = 2)
            rule.waitForIdle()
            rule.onNodeWithText("第 2 轮 · 最多 4 轮").assertExists()
            rule.onNodeWithText("停止执行目标").performClick()
            assertEquals(1, stops)
            state.value = state.value.copy(active = false, goalRound = null,
                chatGoal = goal.copy(phase = GoalPhase.PAUSED, reviewCandidate = "CI 结果待核实"))
            rule.waitForIdle()
            rule.onNodeWithText("CI 结果待核实").assertExists()
            rule.onNodeWithText("标记完成").assertIsNotEnabled()
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun largeTextKeepsSaveVisibleWhileEditingAndScrolling() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val state = ChatState(loading = false, sessionId = "s")
            val saved = mutableListOf<ChatGoal?>()
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.4f)) {
                    ThetaTheme { GoalSheet(state, { saved += it }, null, {}) {} }
                }
            } })
            val save = rule.onNodeWithText(activity.getString(R.string.goal_save))
            save.assertIsDisplayed().assertIsNotEnabled()
            val fields = rule.onAllNodes(hasSetTextAction())
            fields[0].performScrollTo().performTextInput("整理资料")
            fields[1].performScrollTo().performTextInput("补充验收结果")
            save.assertIsDisplayed().assertIsEnabled()
            val top = save.fetchSemanticsNode().boundsInRoot.top
            fields.onLast().performScrollTo().performTextInput("验收记录")
            save.assertIsDisplayed().assertIsEnabled()
            assertEquals(top, save.fetchSemanticsNode().boundsInRoot.top, 1f)
            save.performClick()
            assertEquals("整理资料", saved.single()?.objective)
            assertEquals("验收记录", saved.single()?.evidence)
        } finally { controller.pause().stop().destroy() }
    }
}
