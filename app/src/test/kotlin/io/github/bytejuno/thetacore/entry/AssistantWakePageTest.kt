package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.Role as MessageRole
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.subagent.sampleCatalog
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-rCN-w390dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantWakePageTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun capture(name: String) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "wake-$name.png").outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun settle() { rule.mainClock.advanceTimeBy(900); rule.waitForIdle() }

    @Test fun emptyWakeKeepsHistoryPrivateAndOnlyAnExplicitTapStagesTheScreen() = checkWake(false)
    @Test @Config(qualifiers = "en-w360dp-h720dp-mdpi")
    fun darkWakePreservesTheEditorAndReplyWhenTheRunCompletes() = checkWake(true)

    private fun checkWake(dark: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var sends = 0
            var captures = 0
            var closed = 0
            var expanded = 0
            val old = "Private history"
            val question = if (dark) "When is the next train?" else "下一班车几点出发？"
            val answer = if (dark) "The next train leaves at 14:30 from platform 3." else "14:30 出发，请到 3 号站台候车。"
            var draft by mutableStateOf("")
            var state by mutableStateOf(ChatState(loading = false, sessionId = "s", acceptedMessages = 5,
                messages = listOf(message(MessageRole.USER, textPart(old)))))
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, { draft = it }, {}, {}, {}, { sends++ }, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })
            activity.setContent {
                ThetaTheme(systemDark = dark) {
                    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(
                        Color(0xff42618a), Color(0xffb5d7dc), Color(0xffeac7a7))))) {
                        val snapshot = ChatUiSnapshot(state, ModelSelectionState(sampleCatalog), ChatApprovalSettings(),
                            ChatPersonaState(busy = false), "", ChatDraftSnapshot(draft, emptyList(), null), 0)
                        QuickEntrySurface(snapshot, actions, QuickEntryControls({ expanded++ }, { closed++ }, { captures++ }, false))
                    }
                }
            }
            settle()
            val editor = rule.onNode(hasSetTextAction())
            val id = editor.assertIsDisplayed().assertIsFocused().fetchSemanticsNode().id
            rule.onNodeWithText(old).assertDoesNotExist()
            val suggestion = rule.onNodeWithText(activity.getString(R.string.quick_dock_summary))
            suggestion.assertIsDisplayed()
            assertEquals(0, captures)
            assertEquals(0, sends)
            capture(if (dark) "dark" else "light")
            val options = rule.onNodeWithContentDescription(activity.getString(R.string.session_more))
            options.assertIsDisplayed().performClick()
            rule.onNodeWithContentDescription(activity.getString(R.string.quick_expand)).assertIsDisplayed()
            options.performClick()
            suggestion.performClick()
            settle()
            assertEquals(1, captures)
            assertEquals(0, sends)
            assertEquals(activity.getString(R.string.quick_workflow_summary_prompt), draft)
            suggestion.assertDoesNotExist()
            assertEquals(id, editor.fetchSemanticsNode().id)
            rule.runOnIdle {
                draft = ""
                state = state.copy(acceptedMessages = 6, active = true,
                    messages = state.messages + message(MessageRole.USER, textPart(question)))
            }
            settle()
            rule.onNodeWithText(question).assertIsDisplayed()
            rule.onNodeWithText(old).assertDoesNotExist()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_stop)).assertIsDisplayed()
            rule.runOnIdle { state = state.copy(active = false,
                messages = state.messages + message(MessageRole.ASSISTANT, textPart(answer))) }
            settle()
            assertEquals(id, editor.fetchSemanticsNode().id)
            rule.onNodeWithText(old).assertDoesNotExist()
            rule.waitUntil(5000) { rule.onAllNodesWithText(answer).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(answer).assertIsDisplayed()
            val bubble = rule.onNodeWithText(question).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            capture(if (dark) "reply-dark" else "reply-light")
            // Tap the blank part of the card alongside the bubble. The backdrop must not receive it.
            rule.onRoot().performTouchInput { click(Offset(40f, bubble.center.y)) }
            assertEquals(0, closed)
            rule.onNodeWithContentDescription(activity.getString(R.string.quick_expand)).performClick()
            assertEquals(1, expanded)
            if (dark) {
                val model = rule.onNodeWithContentDescription(activity.getString(R.string.quick_model_title))
                val start = model.fetchSemanticsNode().boundsInRoot.center
                rule.onRoot().performTouchInput { swipe(start, start + Offset(0f, 120f), durationMillis = 300) }
            } else rule.onRoot().performTouchInput { click(Offset(60f, 72f)) }
            assertEquals(1, closed)
            assertEquals(0, sends)
        } finally { controller.pause().stop().destroy() }
    }
}
