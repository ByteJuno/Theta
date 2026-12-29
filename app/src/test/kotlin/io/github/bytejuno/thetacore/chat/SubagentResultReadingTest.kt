package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.sdk.subagentRunResult
import io.github.bytejuno.thetacore.subagent.Subtask
import io.github.bytejuno.thetacore.subagent.TaskProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubagentResultReadingTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun truncationDoesNotSplitEmojiOrChangeTheParentReceipt() {
        for (output in listOf("x".repeat(4094) + "😀", "x".repeat(4095) + "😀tail", "x".repeat(4097))) {
            val progress = TaskProgress(Subtask("test")) {}
            val receipt = progress.finish(subagentRunResult("child", "run", SubagentStatus.COMPLETED, output))
            val row = progress.snapshot()
            assertEquals(output, receipt.outputText)
            assertEquals(output.length > 4096, row.outputTruncated)
            assertTrue(row.output.length <= 4096)
            assertFalse(row.output.last().isHighSurrogate())
            assertTrue(output.startsWith(row.output))
        }
    }

    @Test fun expandedPreviewScrollsAndCollapsesFromHeaderOnly() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val body = mutableStateOf("结果行\n".repeat(120))
            val truncated = mutableStateOf(true)
            activity.setContent { ThetaTheme { Column { SubagentResultBody(body.value, truncated.value) } } }
            val header = rule.onNodeWithText(activity.getString(R.string.subagent_result_preview))
            val full = rule.onNodeWithText(activity.getString(R.string.subagents_expand_result))
            val axis = SemanticsProperties.VerticalScrollAxisRange
            val panel = rule.onNode(SemanticsMatcher.keyIsDefined(axis), useUnmergedTree = true)
            full.assertDoesNotExist()
            header.assertHasClickAction().performClick()
            rule.onNodeWithText(activity.getString(R.string.subagents_hide_result)).assertDoesNotExist()
            assertTrue(panel.fetchSemanticsNode().boundsInRoot.height <= 208f)
            panel.performTouchInput { swipeUp() }
            rule.waitForIdle()
            assertTrue(panel.fetchSemanticsNode().config[axis].value() > 0f)
            header.performClick()
            panel.assertDoesNotExist()
            rule.runOnIdle { truncated.value = false }
            header.assertDoesNotExist()
            full.performClick()
            rule.onNodeWithText(activity.getString(R.string.chat_result)).performClick()
            panel.assertDoesNotExist()
            rule.runOnIdle { body.value = "短结果" }
            rule.onNodeWithText("短结果").assertIsDisplayed()
            full.assertDoesNotExist()
            rule.runOnIdle { body.value = " ".repeat(4096); truncated.value = true }
            header.assertIsDisplayed().assertHasNoClickAction()
            panel.assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
