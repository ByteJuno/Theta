package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w320dp-h640dp-mdpi")
class AgentPlanPanelTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val plan = AgentPlan(listOf(
        AgentPlanItem("构建", PlanStatus.IN_PROGRESS),
        AgentPlanItem("编译", PlanStatus.COMPLETED, "已生成 APK", child = true),
        AgentPlanItem("测试", PlanStatus.IN_PROGRESS, child = true),
        AgentPlanItem("发布", PlanStatus.SKIPPED, "仅本地验证"),
    ))

    @Test fun countsLeavesAndDraftsForTheSelectedItemOnlyWhenAllowed() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val state = mutableStateOf(ChatState(loading = false, sessionId = "s", executionId = "run", active = true, agentPlan = plan))
            val drafts = mutableListOf<String>()
            var closes = 0
            var accept = false
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
                    AgentPlanPanel(state.value, { text -> accept && drafts.add(text) }) { closes++ }
                } }
            } })
            rule.onNodeWithText("已完成 1 / 3 · 已跳过 1").assertExists()
            rule.onNodeWithText(activity.getString(R.string.agent_plan_source)).assertExists()
            rule.onNodeWithText("构建 › 测试").assertExists()
            rule.onNodeWithText("说明与依据：已生成 APK").assertDoesNotExist()
            rule.onNodeWithText("AI 执行计划").performClick()
            rule.onNodeWithText("说明与依据：已生成 APK").assertExists()
            val action = rule.onNodeWithContentDescription("为第 2 项「构建 › 编译」起草补充要求")
            action.performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.queue_recall_failed)).assertExists()
            rule.runOnIdle {
                assertEquals(0, closes)
                assertEquals(0, drafts.size)
                accept = true
            }
            action.performScrollTo().performClick()
            rule.runOnIdle {
                assertEquals(listOf("关于 AI 执行计划第 2 项「构建 › 编译」，补充要求："), drafts)
                assertEquals(1, closes)
                state.value = state.value.copy(queued = QueuedChatMessage("q", "s", "wait", emptyList(), emptyList(), null, "run", false))
            }
            action.assertDoesNotExist()
            rule.onNodeWithText("说明与依据：仅本地验证").assertExists()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun idlePlansAreReadOnlyAndExpansionTracksTheSessionNotLiveProgress() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val state = mutableStateOf(ChatState(loading = false, sessionId = "s"))
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { AgentPlanPanel(state.value, { error("no draft") }) { error("no navigation") } }
            } })
            val header = rule.onNodeWithText("AI 执行计划")
            header.assertDoesNotExist()
            rule.runOnIdle { state.value = state.value.copy(agentPlan = plan) }
            rule.onNodeWithContentDescription("为第 3 项「构建 › 测试」起草补充要求").assertDoesNotExist()
            header.performClick()
            rule.runOnIdle { state.value = state.value.copy(agentPlan = AgentPlan(listOf(
                AgentPlanItem("验收", PlanStatus.BLOCKED, "等待授权"), AgentPlanItem("记录", PlanStatus.PENDING)))) }
            rule.onNodeWithText("说明与依据：等待授权").assertExists()
            rule.onNodeWithText("记录").assertExists()
            rule.runOnIdle { state.value = state.value.copy(sessionId = "other") }
            rule.onNodeWithText("说明与依据：等待授权").assertDoesNotExist()
            rule.onNodeWithText("受阻").assertExists()
            rule.onNodeWithText("验收").assertExists()
        } finally { controller.pause().stop().destroy() }
    }
}
