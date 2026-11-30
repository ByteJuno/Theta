package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ChatControlSurfacesTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })
    private fun exercise(scale: Float, dark: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity); activity.setContentView(view)
            val message = message(Role.USER, textPart("typo"))
            var state by mutableStateOf(ChatState(loading = false, sessionId = "s", messages = listOf(message), historyRevision = 1))
            var selected: Pair<ChatForkPoint, String?>? = null
            var queued: Boolean? = null
            var cancelled = false
            var approvalOpened = false
            var balanced = false
            var pickedFile = false
            val actions = actions().copy(fork = { point, text -> selected = point to text }, queue = { queued = it },
                approvalSettings = { approvalOpened = true }, balanced = { balanced = true }, files = { pickedFile = true },
                cancelQueue = { cancelled = true; state = state.copy(queued = null) })
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                        val snapshot = ChatUiSnapshot(state, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                            ChatDraftSnapshot("next", emptyList(), null), 0)
                        ChatWindowLayout { compact ->
                            ChatFullAutoBanner(actions.approvalSettings, actions.balanced)
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { ChatMessage(message, snapshot, actions) }
                            ChatComposerSurface(compact, snapshot, actions)
                        }
                    }
                }
            }
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun click(node: SemanticsNodeInteraction) {
                node.assertIsDisplayed().assertIsEnabled()
                assertTrue(node.fetchSemanticsNode().boundsInRoot.height >= 40f)
                node.performClick()
            }
            val warning = node(R.string.chat_full_auto_banner)
            val switch = rule.onNodeWithContentDescription(activity.getString(R.string.chat_full_auto_switch_balanced))
            val warningBounds = warning.fetchSemanticsNode().boundsInRoot
            val switchBounds = switch.fetchSemanticsNode().boundsInRoot
            assertTrue(warningBounds.right <= switchBounds.left)
            assertTrue(warningBounds.center.y in switchBounds.top..switchBounds.bottom)
            click(warning)
            click(switch)
            click(rule.onNodeWithContentDescription(activity.getString(R.string.chat_add_attachment)))
            node(R.string.chat_image_add_photo).assertIsDisplayed()
            node(R.string.chat_image_take_photo).assertIsDisplayed()
            click(node(R.string.document_choose))
            rule.runOnIdle { assertTrue(approvalOpened && balanced && pickedFile) }
            click(rule.onNodeWithContentDescription(activity.getString(R.string.chat_message_actions)).performScrollTo())
            click(node(R.string.chat_controls_edit_resend))
            val editor = rule.onNode(hasSetTextAction() and hasText("typo")).performScrollTo()
            editor.assertIsDisplayed()
            assertTrue(editor.fetchSemanticsNode().boundsInRoot.height >= 48f)
            editor.performTextReplacement("corrected")
            click(node(R.string.chat_controls_fork_send).performScrollTo())
            rule.runOnIdle { assertEquals("corrected", selected!!.second); state = state.copy(active = true) }
            click(node(R.string.chat_controls_queue)); rule.runOnIdle { assertEquals(false, queued) }
            click(node(R.string.chat_controls_interrupt)); rule.runOnIdle {
                assertEquals(true, queued)
                state = state.copy(queued = QueuedChatMessage("q", "s", "next", emptyList(), emptyList(), null, "run", false, true))
            }
            click(node(R.string.chat_controls_edit_queue).performScrollTo())
            rule.runOnIdle { assertTrue(cancelled) }
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun englishControlsAndForkEditorDispatchExpectedActions() = exercise(1f, false)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseSmallScreenLargeTextControlsRemainReachable() = exercise(2f, true)

    @Test fun toolTurnShowsOneCardAndOnlyVisibleRepliesHaveActions() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val binding = callBinding("test", "request", null, 0, "wire")
            val user = message(Role.USER, textPart("Check the time"))
            val call = message(Role.ASSISTANT, reasoningPart(null, null), toolCallPart(binding, "host_clock", "{}"))
            val result = message(Role.TOOL, toolResultPart(binding.callId, "12:00"))
            val opaque = message(Role.ASSISTANT, textPart(" "), reasoningPart(null, null))
            val reply = message(Role.ASSISTANT, textPart("It is noon."))
            var chat by mutableStateOf(ChatState(loading = false, sessionId = "s",
                messages = listOf(user, call, result, opaque, reply), historyRevision = 1))
            var selected: ChatForkPoint? = null
            val actions = actions().copy(fork = { point, _ -> selected = point })
            view.setContent {
                val snapshot = ChatUiSnapshot(chat,
                    ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                    ChatDraftSnapshot("", emptyList(), null), 0)
                MaterialTheme { Column { ChatReadingFlow(snapshot, actions) } }
            }
            val menus = rule.onAllNodesWithContentDescription(activity.getString(R.string.chat_message_actions))
            menus.assertCountEquals(2)
            rule.onNodeWithText("Check the time").assertIsDisplayed()
            val clockPill = activity.getString(R.string.chat_tool_capsule, activity.getString(R.string.chat_builtin_clock),
                activity.getString(R.string.chat_tool_pending))
            rule.onNodeWithText(clockPill).assertIsDisplayed()
            rule.onNodeWithText("host_clock", substring = true).assertDoesNotExist()
            rule.onNodeWithText("12:00").assertDoesNotExist()
            val replyNode = rule.onNodeWithText("It is noon.").assertIsDisplayed()
            val replyTop = replyNode.fetchSemanticsNode().boundsInRoot.top
            rule.runOnIdle {
                chat = chat.copy(historyRevision = 2, messages = listOf(user, call, result, opaque,
                    message(Role.ASSISTANT, textPart("It is noon."))))
            }
            menus[1].performClick()
            rule.onNodeWithText(activity.getString(R.string.chat_controls_regenerate)).assertIsEnabled().performClick()
            rule.runOnIdle {
                assertEquals(ChatForkPoint("s", 2, 4, Role.ASSISTANT), selected)
                chat = chat.copy(messages = listOf(user, call, reply))
            }
            assertEquals(replyTop, replyNode.fetchSemanticsNode().boundsInRoot.top, 0f)
            menus[1].performClick()
            rule.onNodeWithText(activity.getString(R.string.chat_controls_regenerate)).assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun attachedQueueHasOneActionSurface() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity); activity.setContentView(view)
            val doc = io.github.bytejuno.thetacore.agent.ledger.ComposerDocument("doc", "data.txt", "text/plain", 5, "hello")
            val queued = QueuedChatMessage("q", "s", "next", emptyList(), listOf(doc), null, "run", false, true)
            val snapshot = ChatUiSnapshot(ChatState(loading = false, sessionId = "s", queued = queued),
                ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                ChatDraftSnapshot("next", emptyList(), null, listOf(doc)), 0)
            view.setContent { MaterialTheme { ChatWindowLayout { compact ->
                Spacer(Modifier.weight(1f)); ChatComposerSurface(compact, snapshot, actions())
            } } }
            val nodes = rule.onAllNodesWithText(activity.getString(R.string.chat_controls_cancel_queue))
            nodes.assertCountEquals(1)
        } finally { controller.pause().stop().destroy() }
    }
}
