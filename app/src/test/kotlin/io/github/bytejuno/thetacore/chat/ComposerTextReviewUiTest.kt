package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.ui.theme.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
class ComposerTextReviewUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun materialMessageCanBeCorrectedOrCancelledWithoutSending() = exercise(UiStyle.MATERIAL3, false)
    @Test fun quickHyperComposerCanConvertTheFullEditWithoutSending() = exercise(UiStyle.HYPER, true)

    private fun exercise(style: UiStyle, quick: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val draft = ChatComposerDraft("原文")
            val sent = mutableListOf<String>()
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, draft::edit, {}, {}, {},
                { sent += draft.input }, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })
            activity.setContent {
                ThetaTheme {
                    val snapshot = ChatUiSnapshot(ChatState(loading = false, sessionId = "s"),
                        ModelSelectionState(loading = false), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                        ChatDraftSnapshot(draft.input, draft.images, null, draft.documents, reviewing = draft.review != null), 0)
                    ChatComposerContent(quick, snapshot, actions, quickFocus = if (quick) remember { FocusRequester() } else null)
                    ComposerTextReviewSheet(draft) { true }
                }
            }
            fun button(id: Int) = rule.onNodeWithText(activity.getString(id))
            val pasted = "word ".repeat(6_400) + "尾😀"
            val editor = rule.onNode(hasSetTextAction())
            editor.performTextReplacement(pasted)
            button(R.string.composer_review_title).assertExists()
            val send = rule.onNodeWithContentDescription(activity.getString(R.string.chat_send))
            send.assertIsNotEnabled()
            button(R.string.composer_review_replace).assertIsNotEnabled()
            val reviewed = rule.onNode(hasText(pasted) and hasSetTextAction())
            reviewed.assertExists()
            if (quick) {
                button(R.string.composer_review_attach).performScrollTo().assertIsEnabled().performClick()
                rule.runOnIdle {
                    assertEquals(pasted, draft.documents.single().text)
                    assertEquals("", draft.input)
                }
            } else {
                rule.onNodeWithContentDescription(activity.getString(R.string.cancel)).performClick()
                editor.assertTextContains("原文").performTextReplacement(pasted)
                reviewed.performTextReplacement("核对后")
                button(R.string.composer_review_replace).performScrollTo().assertIsEnabled().performClick()
                editor.assertTextContains("核对后")
                rule.runOnIdle { assertEquals("核对后", draft.input); assertTrue(draft.documents.isEmpty()) }
            }
            button(R.string.composer_review_title).assertDoesNotExist()
            rule.runOnIdle { assertTrue(sent.isEmpty()); assertNull(draft.review) }
        } finally { controller.pause().stop().destroy() }
    }
}
