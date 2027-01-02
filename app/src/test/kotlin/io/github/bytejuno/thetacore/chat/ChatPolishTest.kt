package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.provider.ModelSelectionState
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
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatPolishTest {
    @get:Rule val rule = createEmptyComposeRule(effectContext = object : MotionDurationScale {
        override val scaleFactor = 0f
    })
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    @Test fun zeroMotionRunningApprovalAndDrawer() = exercise(1f)

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseSmallScreenLargeTextStopAndDrawer() = exercise(1.6f)

    private fun exercise(scale: Float) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val binding = callBinding("local", "request", "response", 0, "wire")
            val call = toolCallPart(binding, "Read document", """{"path":"note.md"}""")
            val record = InvocationRecord(2, 1,
                InvocationInput(BindingValue.copyOf(binding), "chain", "s", "run", "step", 0, call.argsJson, null, false, Risk.READ, modelName = call.name),
                null, Status.RUNNING, Risk.READ, null, null, emptyList(), null, null, emptyList(), null, false, false)
            var state by mutableStateOf(ChatState(loading = false, active = true, sessionId = "s",
                sessions = listOf(SessionPreview("s", "A long session title with details that remain searchable")),
                messages = listOf(message(Role.USER, textPart("Review the document"))), historyRevision = 1))
            var stopped = 0
            var created = 0
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ChatDrawerTestTheme(systemDark = scale > 1f) {
                        DefaultChatSurface(ChatUiSnapshot(state, ModelSelectionState(), ChatApprovalSettings(mode = ApprovalMode.FULL_AUTO),
                            ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0),
                            actions().copy(stop = { stopped++ }, newSession = { created++ }))
                    }
                }
            }
            fun text(resource: Int) = activity.getString(resource)
            fun capture(scene: String) {
                val directory = System.getenv("THETA_UI_EVIDENCE") ?: return
                val file = File(directory, "polish-$scale-$scene.png")
                file.parentFile!!.mkdirs()
                file.outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.onNodeWithText(text(R.string.chat_running)).assertIsDisplayed()
            for (label in listOf("Full auto", "Full-auto", "全自动", "省心模式", "严格模式")) {
                rule.onAllNodes(hasText(label, substring = true, ignoreCase = true)).assertCountEquals(0)
            }
            val stop = rule.onNodeWithContentDescription(text(R.string.chat_stop))
            stop.assertIsDisplayed().performClick()
            assertTrue(stop.fetchSemanticsNode().boundsInRoot.height >= 48)
            rule.runOnIdle { assertEquals(1, stopped) }
            capture("running")
            rule.runOnIdle { state = state.copy(messages = listOf(message(Role.ASSISTANT, call)), records = mapOf(binding.callId to record)) }
            rule.onNodeWithText(text(R.string.chat_running)).assertDoesNotExist()
            val runningPill = rule.onNodeWithText(formatTimelineToolTitle(call.name, "note.md"))
            runningPill.assertIsDisplayed()
            rule.onNodeWithText(call.argsJson).assertDoesNotExist()
            runningPill.performClick()
            rule.onNodeWithText(call.argsJson).assertIsDisplayed()
            val pending = record.copy(state = Status.WAITING_APPROVAL,
                pending = ApprovalRequest("approval", binding.callId, "digest", "version", 1, Risk.WRITE, emptyList(), false))
            rule.runOnIdle { state = state.copy(records = mapOf(binding.callId to pending)) }
            rule.onAllNodesWithText(text(R.string.chat_tool_approval)).assertCountEquals(1)
            rule.onNodeWithText(text(R.string.chat_allow)).assertIsDisplayed()
            capture("approval")
            rule.runOnIdle { state = state.copy(messages = emptyList(), records = emptyMap()) }
            rule.onNodeWithContentDescription(text(R.string.chat_open_drawer)).performClick()
            rule.onNodeWithText(text(R.string.chat_new_wait_for_run)).assertDoesNotExist()
            rule.onNode(hasStateDescription(text(R.string.drawer_running))).assertIsDisplayed()
            val titles = mutableListOf<TextLayoutResult>()
            rule.onNode(hasText("A long session title with details that remain searchable") and
                hasAnyAncestor(hasStateDescription(text(R.string.drawer_running))), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(titles)) }
            assertEquals(1, titles.single().lineCount)
            assertTrue(titles.single().isLineEllipsized(0))
            rule.onNodeWithContentDescription(text(R.string.chat_drawer_new_chat)).assertIsEnabled()
            val labels = mutableListOf<TextLayoutResult>()
            rule.onNodeWithText(activity.getString(if (scale > 1.25f) R.string.drawer_running_compact else R.string.drawer_running_short, 1), useUnmergedTree = true)
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(labels)) }
            capture("drawer-running")
            // Check the actual last glyph, including wrapped lines. Fractional font metrics
            // can report overflow on an otherwise fully visible, rounded text box.
            val label = labels.single()
            val last = label.layoutInput.text.length - 1
            val bounds = label.getBoundingBox(last)
            assertEquals(last + 1, label.getLineEnd(label.lineCount - 1, visibleEnd = true))
            assertTrue("Counter $bounds outside ${label.size}",
                bounds.width > 0 && bounds.left >= -1f && bounds.right <= label.size.width + 1f &&
                    bounds.top >= -1f && bounds.bottom <= label.size.height + 1f)
            rule.runOnIdle { state = state.copy(active = false, pending = true) }
            rule.onNodeWithText(text(R.string.chat_new_wait_for_run)).assertDoesNotExist()
            rule.onNode(hasStateDescription(text(R.string.drawer_waiting))).assertIsDisplayed()
            rule.onNodeWithContentDescription(text(R.string.chat_drawer_new_chat)).assertIsEnabled()
            rule.runOnIdle { state = state.copy(pending = false) }
            rule.onNodeWithText(text(R.string.chat_new_wait_for_run)).assertDoesNotExist()
            val menu = rule.onNodeWithContentDescription(text(R.string.session_more))
            menu.assertIsDisplayed().assertIsEnabled()
            assertTrue(menu.fetchSemanticsNode().boundsInRoot.width >= 44)
            menu.performClick()
            rule.onNodeWithText(text(R.string.session_rename)).assertIsDisplayed()
            rule.onNodeWithText(text(R.string.session_rename)).performClick()
            rule.onNodeWithText(text(R.string.chat_close)).performClick()
            rule.onNodeWithText(text(R.string.chat_search_sessions)).performClick()
            rule.onNode(hasSetTextAction() and hasText(text(R.string.chat_search_sessions))).performTextInput("searchable")
            rule.onNodeWithText("A long session title with details that remain searchable").assertIsDisplayed()
            capture("drawer-search")
            rule.onNodeWithText(text(R.string.cancel)).performClick()
            rule.onNodeWithContentDescription(text(R.string.chat_drawer_new_chat)).assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(1, created) }
        } finally { controller.pause().stop().destroy() }
    }
}
