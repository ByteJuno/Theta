package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.agent.run.ChatGoal
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.agent.run.GoalCheckpoint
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
}
