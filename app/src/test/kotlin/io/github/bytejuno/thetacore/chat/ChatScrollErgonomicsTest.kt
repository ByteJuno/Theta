package io.github.bytejuno.thetacore.chat

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.provider.ConfiguredProvider
import io.github.bytejuno.thetacore.provider.EnabledModel
import io.github.bytejuno.thetacore.provider.ModelBindings
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.provider.ProviderConnection
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChatScrollErgonomicsTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun actions() = ChatUiActions(
        newSession = {}, selectSession = {}, deleteSession = {}, moreSessions = {},
        older = {}, latest = {}, olderReplies = {}, continueSavedStep = {},
        edit = {}, removeImage = {}, gallery = {}, camera = {}, send = {}, stop = {},
        plugins = {}, settings = {}, providers = {}, selectModel = {}, selectPersona = {},
        reloadPersona = {}, decide = { _, _, _ -> }, resolve = { _, _, _ -> },
        recover = { _, _, _, _ -> }, input = { _, _, _ -> },
        userImage = { _, _ -> null }, generatedImage = { _, _ -> null },
    )

    private fun readyModels(): ModelSelectionState {
        val model = EnabledModel(modelId = "gpt-5")
        val catalog = ProviderCatalog(
            providers = listOf(ConfiguredProvider(ProviderConnection("p", "OpenAI", "https://example.invalid"), listOf(model))),
            bindings = ModelBindings(activeChatModelRef = ModelRef("p", "gpt-5")),
        )
        return ModelSelectionState(loading = false, catalog = catalog)
    }

    private fun snapshot(
        chat: ChatState,
        draft: String = "",
        tailAnchorToken: Long = 0L,
        models: ModelSelectionState = ModelSelectionState(loading = false),
    ) = ChatUiSnapshot(
        chat = chat,
        models = models,
        approval = ChatApprovalSettings(),
        persona = ChatPersonaState(busy = false),
        stream = "",
        draft = ChatDraftSnapshot(draft, emptyList(), null),
        enabledPlugins = 0,
        tailAnchorToken = tailAnchorToken,
    )

    @Test fun tailAnchorIgnoresJitterAndHorizontalSwipesAndDismissesImeOnVerticalDrag() {
        var dismissed = 0
        val tail = ChatTailAnchor(onUserVerticalDrag = { dismissed++ })

        // Tiny sub-slop vertical jitter does not break tail following or dismiss IME.
        tail.onPreScroll(Offset(0f, 1.5f), NestedScrollSource.UserInput)
        assertTrue(tail.following)
        assertEquals(0, dismissed)

        // Horizontal drags (drawer / tables / code blocks) neither release follow nor dismiss IME.
        tail.onPreScroll(Offset(32f, 4f), NestedScrollSource.UserInput)
        assertTrue(tail.following)
        assertEquals(0, dismissed)

        // Programmatic/side-effect scroll never releases follow or dismisses IME.
        tail.onPreScroll(Offset(0f, 40f), NestedScrollSource.SideEffect)
        assertTrue(tail.following)
        assertEquals(0, dismissed)

        // Deliberate upward-reading drag releases follow and triggers IME dismissal.
        tail.onPreScroll(Offset(0f, 24f), NestedScrollSource.UserInput)
        assertFalse(tail.following)
        assertEquals(1, dismissed)

        // Downward vertical drag also triggers IME dismissal while keeping follow untouched.
        tail.onPreScroll(Offset(0f, -24f), NestedScrollSource.UserInput)
        assertFalse(tail.following)
        assertEquals(2, dismissed)
    }

    @Test fun sendingWhileScrolledUpJumpsBackToLatestMessageEvenWhenReplyAlreadyCommitted() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val initial = (1..14).flatMap { turn ->
                listOf(
                    message(Role.USER, textPart("Question $turn\n" + "line ".repeat(12))),
                    message(Role.ASSISTANT, textPart("Answer $turn\n" + "detail ".repeat(18))),
                )
            }
            var current by mutableStateOf(
                snapshot(ChatState(loading = false, sessionId = "scroll-send", messages = initial)),
            )
            view.setContent {
                ThetaTheme {
                    Box(Modifier.height(420.dp)) {
                        Column(Modifier.fillMaxSize()) {
                            ChatReadingFlow(current, actions())
                        }
                    }
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("Answer 14", substring = true).assertIsDisplayed()

            // User scrolls up to read earlier history; jump-to-bottom pill appears.
            val jumpDesc = activity.getString(R.string.chat_nav_jump_bottom)
            repeat(5) {
                rule.onRootCompat().performTouchInput { swipeDown(startY = top + 60f, endY = bottom - 60f) }
                rule.waitForIdle()
            }
            rule.onNodeWithContentDescription(jumpDesc).assertIsDisplayed()

            // Simulate user sending (tailAnchorToken + acceptedMessages increment) even if an assistant
            // message arrived before the user-only frame rendered.
            val sentUser = message(Role.USER, textPart("Follow-up question now"))
            val fastAssistant = message(Role.ASSISTANT, textPart("Immediate follow-up answer"))
            rule.runOnIdle {
                current = current.copy(
                    chat = current.chat.copy(
                        acceptedMessages = current.chat.acceptedMessages + 1,
                        messages = current.chat.messages + sentUser + fastAssistant,
                    ),
                    tailAnchorToken = current.tailAnchorToken + 1,
                )
            }
            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Immediate follow-up answer").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
            rule.onNodeWithText("Immediate follow-up answer").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun tailAnchorTokenReturnsToBottomOnRetryWithoutAppendingUserMessage() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val initial = (1..14).flatMap { turn ->
                listOf(
                    message(Role.USER, textPart("Prompt $turn\n" + "word ".repeat(12))),
                    message(Role.ASSISTANT, textPart("Reply $turn\n" + "text ".repeat(18))),
                )
            }
            var current by mutableStateOf(
                snapshot(ChatState(loading = false, sessionId = "scroll-retry", messages = initial)),
            )
            view.setContent {
                ThetaTheme {
                    Box(Modifier.height(420.dp)) {
                        Column(Modifier.fillMaxSize()) {
                            ChatReadingFlow(current, actions())
                        }
                    }
                }
            }
            rule.waitForIdle()
            val jumpDesc = activity.getString(R.string.chat_nav_jump_bottom)
            repeat(5) {
                rule.onRootCompat().performTouchInput { swipeDown(startY = top + 60f, endY = bottom - 60f) }
                rule.waitForIdle()
            }
            rule.onNodeWithContentDescription(jumpDesc).assertIsDisplayed()

            // Simulate user tapping Retry / Continue while scrolled up (no new USER message appended).
            rule.runOnIdle {
                current = current.copy(
                    chat = current.chat.copy(active = true),
                    tailAnchorToken = current.tailAnchorToken + 1,
                )
            }
            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Reply 14", substring = true).assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
            rule.onNodeWithText("Reply 14", substring = true).assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun committedRichMarkdownTailGrowthStaysRevealedWhenFollowing() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val initial = (1..8).flatMap { turn ->
                listOf(
                    message(Role.USER, textPart("Turn $turn question")),
                    message(Role.ASSISTANT, textPart("Turn $turn reply")),
                )
            }
            var current by mutableStateOf(
                snapshot(ChatState(loading = false, sessionId = "scroll-markdown", messages = initial)),
            )
            view.setContent {
                ThetaTheme {
                    Box(Modifier.height(380.dp)) {
                        Column(Modifier.fillMaxSize()) {
                            ChatReadingFlow(current, actions())
                        }
                    }
                }
            }
            rule.waitForIdle()
            val richReply = buildString {
                appendLine("# Summary Heading")
                appendLine()
                repeat(4) { idx ->
                    appendLine("```kotlin")
                    appendLine("val block$idx = ${idx * 10}")
                    appendLine("println(block$idx)")
                    appendLine("```")
                    appendLine()
                }
                append("FINAL_TAIL_MARKER")
            }
            rule.runOnIdle {
                current = current.copy(
                    chat = current.chat.copy(
                        messages = current.chat.messages + message(Role.ASSISTANT, textPart(richReply)),
                    ),
                )
            }
            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("FINAL_TAIL_MARKER", substring = true).assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
            rule.onNodeWithText("FINAL_TAIL_MARKER", substring = true).assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun tappingSendClearsComposerFocusToDismissSoftKeyboard() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            var draft by mutableStateOf("")
            var sent = 0
            val uiActions = actions().copy(
                edit = { draft = it },
                send = { sent++ },
            )
            view.setContent {
                MaterialTheme {
                    ChatComposerSurface(
                        compact = false,
                        snapshot = snapshot(ChatState(loading = false, sessionId = "s"), draft = draft, models = readyModels()),
                        actions = uiActions,
                    )
                }
            }
            val field = rule.onNode(hasSetTextAction())
            field.performClick().performTextInput("Hello Theta")
            field.assertIsFocused()

            rule.onNodeWithContentDescription(activity.getString(R.string.chat_send)).performClick()
            rule.waitForIdle()
            assertEquals(1, sent)
            field.assertIsNotFocused()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onRootCompat() =
        onNode(androidx.compose.ui.test.isRoot())
}
