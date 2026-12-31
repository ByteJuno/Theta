package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.Role as MessageRole
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w320dp-h640dp-mdpi")
class QuickEntryLayoutTest {
    private fun semantics(view: View): SemanticsOwner? {
        view.javaClass.methods.firstOrNull { it.name == "getSemanticsOwner" && it.parameterCount == 0 }
            ?.let { return it.invoke(view) as SemanticsOwner }
        if (view is ViewGroup) for (index in 0 until view.childCount) semantics(view.getChildAt(index))?.let { return it }
        return null
    }
    private fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
    private fun checkLayout(fontScale: Float, dark: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var sends = 0; var captures = 0; var expansions = 0
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { sends++ }, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })
            val snapshot = ChatUiSnapshot(ChatState(loading = false, sessionId = "session"), ModelSelectionState(),
                ChatApprovalSettings(), ChatPersonaState(busy = false), "", ChatDraftSnapshot("Check this draft", emptyList(), null), 0)
            val compose = ComposeView(activity)
            activity.setContentView(compose)
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                        QuickEntrySurface(snapshot, actions, QuickEntryControls({ expansions++ }, {}, { captures++ }, false))
                    }
                }
            }
            repeat(26) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                compose.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY))
                compose.layout(0, 0, 320, 320)
            }
            val all = nodes(requireNotNull(semantics(compose)).unmergedRootSemanticsNode)
            val send = all.first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(R.string.chat_send)) == true }
            assertTrue("Send visible: ${send.boundsInRoot}", send.boundsInRoot.height >= 24 && send.boundsInRoot.bottom <= 320)
            val input = all.first { it.config.getOrNull(SemanticsProperties.EditableText) != null }
            assertTrue(input.boundsInRoot.height >= 36)
            for (label in listOf(R.string.chat_add_attachment, R.string.quick_expand, R.string.quick_capture, R.string.quick_model_title, R.string.chat_close)) {
                val text = all.first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(label)) == true }
                assertTrue("Action remains visible: ${text.boundsInRoot}", text.boundsInRoot.width > 0 && text.boundsInRoot.bottom <= 320)
            }
            assertEquals(0, sends); assertEquals(0, captures); assertEquals(0, expansions)
            val clickable = all.first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(R.string.quick_capture)) == true }
            val model = all.first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(R.string.quick_model_title)) == true }
            assertTrue("Model sits above the draft", model.boundsInRoot.bottom <= input.boundsInRoot.top)
            assertTrue("Capture sits beside the input", clickable.boundsInRoot.right <= input.boundsInRoot.left)
            assertTrue("Capture remains reachable", clickable.boundsInRoot.height >= 48 && clickable.boundsInRoot.right <= 320)
            assertTrue("Send sits beside the input", input.boundsInRoot.right <= send.boundsInRoot.left)
            var actionNode: SemanticsNode? = clickable
            while (actionNode != null && actionNode.config.getOrNull(SemanticsActions.OnClick) == null) actionNode = actionNode.parent
            requireNotNull(actionNode?.config?.getOrNull(SemanticsActions.OnClick)?.action).invoke()
            assertEquals(1, captures); assertEquals(0, sends)
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun smallEnglishLightWindowPreservesMainActions() = checkLayout(1f, false)
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun chineseLargeTextDarkWindowPreservesMainActions() = checkLayout(1.5f, true)

    @Test fun sharePromptEndsOnAcceptanceAndStaysGoneAfterRestoringTheSentChat() {
        val ready = QuickEntryControls({}, {}, {}, false, message = R.string.quick_share_ready)
        val draft = ChatState(loading = false, sessionId = "share", acceptedMessages = 7L)
        assertSame(ready, ready.feedbackFor(draft, 7L))
        assertSame(ready, ready.feedbackFor(draft.copy(pending = true), 7L))
        assertNull(ready.feedbackFor(draft.copy(acceptedMessages = 8L), 7L))
        val restored = draft.copy(acceptedMessages = 0L,
            messages = listOf(message(MessageRole.USER, textPart("Sent share"))))
        assertNull(ready.feedbackFor(restored, 0L))
        val failure = ready.copy(message = R.string.quick_share_session_unavailable, retry = {})
        assertSame(failure, failure.feedbackFor(restored, 0L))
        assertSame(ready, ready.feedbackFor(draft.copy(sessionId = "other", acceptedMessages = 8L), 8L))
    }

    @Test fun assistantProjectionKeepsTheOriginalLedgerOffsetsAndOnlyTheRequestedTurns() {
        val history = listOf(message(MessageRole.USER, textPart("Old question")),
            message(MessageRole.ASSISTANT, textPart("Old answer")),
            message(MessageRole.USER, textPart("New question")),
            message(MessageRole.ASSISTANT, textPart("New answer")))
        val state = ChatState(loading = false, sessionId = "s", messageOffset = 27L, messages = history)
        assertFalse(state.hasAssistantWork())
        assertTrue(state.copy(active = true).hasAssistantWork())
        assertTrue(state.copy(pending = true).hasAssistantWork())
        val latest = state.assistantTurns(1)
        assertEquals(29L, latest.messageOffset)
        assertEquals(history.takeLast(2), latest.messages)
        assertSame(history.last(), latest.messages.last())
        assertEquals(history, state.assistantTurns(2).messages)
    }
}
