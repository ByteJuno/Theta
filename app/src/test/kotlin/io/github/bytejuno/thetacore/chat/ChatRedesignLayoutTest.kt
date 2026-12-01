package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w640dp-h640dp-mdpi")
class ChatRedesignLayoutTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    @Test fun shortDrawerCanSelectSessionsBeforeAndDuringSearch() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            var selections = 0
            var settingsVisits = 0
            val actions = actions().copy(
                selectSession = { assertEquals("s", it); selections++ },
                settings = { settingsVisits++ },
            )
            view.setContent {
                Box { Box(Modifier.width(640.dp).height(320.dp)) {
                    ThetaTheme {
                        DefaultChatSurface(ChatUiSnapshot(ChatState(loading = false, sessionId = "s",
                            sessions = listOf(SessionPreview("s", "Existing conversation"))), ModelSelectionState(),
                            ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                            ChatDraftSnapshot("", emptyList(), null), 0), actions)
                    }
                } }
            }
            fun open() = rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick()
            repeat(2) { pass ->
                open()
                if (pass == 1) {
                    rule.onNodeWithText(activity.getString(R.string.chat_search_sessions)).performClick()
                    rule.onNode(isFocused() and hasSetTextAction()).performTextInput("Existing")
                }
                val list = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                    SemanticsMatcher("drawer list") { it.boundsInRoot.right <= 316f })
                assertTrue("A short drawer must reserve a usable session viewport",
                    list.fetchSemanticsNode().boundsInRoot.height >= 48f)
                list.performScrollToNode(hasText("Existing conversation"))
                rule.onNodeWithText("Existing conversation").assertIsDisplayed().performTouchInput { click() }
                rule.runOnIdle { assertEquals(pass + 1, selections) }
            }
            open()
            rule.onNodeWithText(activity.getString(R.string.chat_settings)).assertIsDisplayed().performTouchInput { click() }
            rule.runOnIdle { assertEquals(1, settingsVisits) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun deeplyNestedQuotesRemainReadableInNarrowMessage() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                ThetaTheme {
                    Box { Column(Modifier.width(210.dp).height(600.dp).verticalScroll(rememberScrollState())) {
                        MarkdownText("> ".repeat(20) + "Quoted content")
                    } }
                }
            }
            rule.waitUntil(10_000) {
                rule.onAllNodesWithText("Quoted content").fetchSemanticsNodes().isNotEmpty()
            }
            val quote = rule.onNodeWithText("Quoted content").assertIsDisplayed()
            assertTrue("Quote decorations must leave room for the content", quote.fetchSemanticsNode().boundsInRoot.width > 0f)
        } finally { controller.pause().stop().destroy() }
    }
}
