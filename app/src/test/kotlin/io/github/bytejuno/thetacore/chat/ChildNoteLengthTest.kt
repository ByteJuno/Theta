package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.subagent.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
class ChildNoteLengthTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun overlongPasteCannotSendPreviousQueuedDraft() = checkPaste(false)
    @Test fun overlongPasteCannotSendPreviousLiveDraft() = checkPaste(true)

    private fun checkPaste(live: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val sent = mutableListOf<String>()
            val row = if (live) Subtask("任务", stage = TaskStage.RUNNING, liveNote = LiveNoteState.AVAILABLE)
                else Subtask("任务", supplement = SupplementState.AVAILABLE)
            controller.get().setContent { ThetaTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SubagentTaskRow(1, row, null, sendNote = { sent.add(it) })
                }
            } }
            rule.onNodeWithText(if (live) "补充给下一步" else "补充任务要求").performClick()
            val field = rule.onNode(hasSetTextAction())
            val send = rule.onNodeWithText("发送给此任务")
            field.performTextReplacement("旧草稿")
            send.assertIsEnabled()
            val limit = "a".repeat(SUBAGENT_NOTE_LIMIT - 2) + "😀"
            field.performTextReplacement(limit + "b")
            field.assertTextContains(limit + "b")
            send.assertIsNotEnabled()
            rule.onNodeWithText("补充内容过长", substring = true).assertExists()
            assertTrue(sent.isEmpty())
            field.performTextReplacement(limit)
            rule.onNodeWithText("补充内容过长", substring = true).assertDoesNotExist()
            send.assertIsEnabled().performScrollTo().performClick()
            rule.runOnIdle { assertEquals(listOf(limit), sent) }
        } finally { controller.pause().stop().destroy() }
    }
}
