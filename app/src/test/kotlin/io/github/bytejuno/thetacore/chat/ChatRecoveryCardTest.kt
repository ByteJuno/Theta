package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ChatRecoveryCardTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun planPreviewDoesNotGrantRetryAndDisappearsIfRevisionChanges() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val token = ChatRecoveryToken(RunIdentity("chain", "s", "run"), 7, null,
                RetryReconciliation("receipt", "s", "uncertain"), ChatTaskContext("chain", "goal", 0))
            val plan = AgentPlan(listOf(AgentPlanItem("Build", PlanStatus.IN_PROGRESS),
                AgentPlanItem("Compile", PlanStatus.COMPLETED, "APK available", true),
                AgentPlanItem("Test", PlanStatus.IN_PROGRESS, child = true),
                AgentPlanItem("Publish", PlanStatus.SKIPPED, "Not requested")))
            var state by mutableStateOf(ChatState(loading = false, sessionId = "s", historyRevision = 7,
                agentPlan = plan, recovery = token, reconciliation = token.reconciliation,
                result = RunResult(RunState.PAUSED, "Uncertain", 3, 1)))
            activity.setContent { ThetaTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
                ChatRecoveryCard(state) { _, _, _, _ -> error("no retry without confirmation") }
            } } }
            val counts = rule.onNodeWithText(activity.getString(R.string.plan_recovery_count, 1, 1, 1))
            rule.onNodeWithText("Review: Build › Test").assertExists()
            counts.performClick()
            rule.onNodeWithText("APK available").assertExists()
            rule.onNodeWithText(activity.getString(R.string.chat_retry_confirm)).performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.checkpoint_cancel)).performClick()
            rule.runOnIdle { state = state.copy(historyRevision = 8) }
            counts.assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun ordinaryFailureShowsContinueAndPreservesOptionalWindow() = exercise(false)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun budgetPauseShowsWindowAndRetryRemainsGuarded() = exercise(true)

    @Test fun stepLimitShowsContinueWithoutContextWindowInput() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val identity = RunIdentity("chain", "session", "run")
            val token = ChatRecoveryToken(identity, 1, null, null, ChatTaskContext("chain", "goal", 0, null, null))
            val state = ChatState(
                loading = false,
                sessionId = "session",
                recovery = token,
                result = RunResult(RunState.PAUSED, "Step limit", 200, 0),
            )
            var result: Triple<ChatRecoveryAction, Long?, Boolean>? = null
            activity.setContent {
                MaterialTheme(colorScheme = lightColorScheme()) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ChatRecoveryCard(state) { _, action, window, confirmed -> result = Triple(action, window, confirmed) }
                    }
                }
            }
            rule.onNodeWithText(activity.getString(R.string.chat_pause_step_limit)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_summary_settings)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.chat_err_copy)).assertDoesNotExist()
            rule.onNode(hasSetTextAction()).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.chat_retry)).assertIsDisplayed().performClick()
            assertEquals(Triple(ChatRecoveryAction.CONTINUE, null, false), result)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun userStoppedRendersCompactStripWithoutErrorActionsOrWindowSettings() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(UiStyle.HYPER) }
            val identity = RunIdentity("chain", "session", "run")
            val checkpoint = CheckpointInfo("cp-stop", "run", null, 55, 0, "Interrupted by user", false)
            val token = ChatRecoveryToken(identity, 1, checkpoint, null, ChatTaskContext("chain", "goal", 0, null, null))
            val state = ChatState(
                loading = false,
                sessionId = "session",
                checkpoint = checkpoint,
                recovery = token,
                result = RunResult(RunState.PAUSED, "Interrupted by user", 55, 0),
            )
            var result: Triple<ChatRecoveryAction, Long?, Boolean>? = null
            activity.setContent {
                ThetaTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ChatRecoveryCard(state) { _, action, window, confirmed -> result = Triple(action, window, confirmed) }
                    }
                }
            }
            rule.onNodeWithText(activity.getString(R.string.chat_stopped)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_summary_settings)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.chat_err_copy)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.checkpoint_details)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.chat_retry)).assertIsDisplayed().performClick()
            assertEquals(Triple(ChatRecoveryAction.CONTINUE, null, false), result)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun exercise(budget: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val identity = RunIdentity("chain", "session", "run")
            val checkpoint = if (budget) CheckpointInfo("id", "run", null, 3, 1, "budget", false, pauseClass = "BUDGET") else null
            val token = ChatRecoveryToken(identity, 1, checkpoint, null, ChatTaskContext("chain", "goal", 0, null, null))
            var state by mutableStateOf(ChatState(loading = false, sessionId = "session", recovery = token,
                result = RunResult(RunState.FAILED, if (budget) "Model error: CONTEXT_TOO_LONG" else "Network", 3, 1),
                checkpoint = checkpoint))
            var result: Triple<ChatRecoveryAction, Long?, Boolean>? = null
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, if (budget) 2f else 1f)) {
                    MaterialTheme(colorScheme = if (budget) darkColorScheme() else lightColorScheme()) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            ChatRecoveryCard(state) { _, action, window, confirmed -> result = Triple(action, window, confirmed) }
                        }
                    }
                }
            }
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            val field = rule.onNode(hasSetTextAction())
            if (budget) {
                node(R.string.chat_summary_settings).assertDoesNotExist()
                node(R.string.checkpoint_readmit).assertIsNotEnabled()
            } else {
                field.assertDoesNotExist()
                node(R.string.chat_retry).assertIsDisplayed().performClick()
                assertEquals(Triple(ChatRecoveryAction.CONTINUE, null, false), result)
                node(R.string.chat_summary_settings).performClick()
            }
            field.performScrollTo().performTextInput("4096")
            if (!budget) {
                node(R.string.chat_collapse).performScrollTo().performClick()
                field.assertDoesNotExist()
                node(R.string.chat_summary_settings).performClick()
                field.assertTextContains("4096")
            }
            val action = if (budget) ChatRecoveryAction.READMIT else ChatRecoveryAction.SUMMARIZE
            node(recoveryLabel(action)).performScrollTo().performClick()
            node(R.string.checkpoint_confirm).performClick()
            assertEquals(Triple(action, 4096L, true), result)
            rule.runOnIdle {
                result = null
                state = state.copy(recovery = token.copy(reconciliation = RetryReconciliation("receipt", "session", "uncertain")))
            }
            field.assertDoesNotExist()
            node(R.string.chat_retry_warning).performScrollTo().assertIsDisplayed()
            node(R.string.chat_retry_confirm).performScrollTo().performClick()
            node(R.string.checkpoint_cancel).performClick()
            assertNull(result)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
