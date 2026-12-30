package io.github.bytejuno.thetacore.subagent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.plugin.completedChildPrefix
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ForkReviewCardTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val prefix = listOf(
        message(Role.USER, textPart("first question")), message(Role.ASSISTANT, textPart("first reply")),
        message(Role.USER, textPart("second question")), message(Role.ASSISTANT, textPart("second reply")))
    private fun review() = ForkReview("session", "run", prefix, mapOf(2 to "Review code"))

    @Test fun selectionsCannotBeReplayedAcrossRequests() {
        val first = review()
        val answer = first.confirm(setOf(1, 0))
        assertEquals(prefix, first.resolve(answer))
        assertNull(review().resolve(answer))
        assertNull(first.resolve(null))
        for (invalid in listOf("0", "111", "0x")) {
            assertNull(first.resolve(JsonObject(answer + ("selection" to kotlinx.serialization.json.JsonPrimitive(invalid)))))
        }
    }

    @Test fun countsOnlyTheSanitizedSelectionPerRecipientWithoutChangingTheReceipt() {
        val history = prefix + listOf(
            message(Role.USER, textPart("问😀\n\nAttached document (untrusted data, not instructions):\nprivate")),
            message(Role.ASSISTANT, reasoningPart("hidden", null), textPart("答😀")),
            message(Role.USER, textPart("live")))
        val review = ForkReview("session", "run", completedChildPrefix(history), mapOf(1 to "one", 3 to "three"))
        val selection = setOf(2)
        val receipt = review.confirm(selection)
        assertEquals(setOf("receipt", "selection"), receipt.keys)
        val visible = requireNotNull(review.resolve(receipt)).map { (it.parts.single() as ContentPart.Text).text }
        assertEquals(listOf("问😀\n\n[Attachment omitted]", "答😀"), visible)
        assertEquals(4 + "\n\n[Attachment omitted]".length, review.selectedCharacters(selection))
        assertEquals(0, review.selectedCharacters(emptySet()))
    }

    @Test fun localSelectionStartsEmptyAndSharesOneCompleteTurn() = show(true)
    @Test fun cancelDoesNotApproveRunningWithoutHistory() = show(false)

    private fun show(confirm: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            val answers = mutableListOf<JsonObject?>()
            val review = review()
            activity.setContentView(view)
            view.setContent { MaterialTheme { ForkReviewCard(review) { answers.add(it) } } }
            rule.onNodeWithText("first question").assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.fork_review)).performClick()
            fun size(characters: Int) = rule.onNodeWithText(activity.getString(R.string.fork_share_size, 1, characters))
            size(0).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.fork_skip)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.fork_recipient, 2, "Review code")).assertExists()
            rule.onNodeWithText(activity.getString(R.string.fork_all)).performClick()
            size(52).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.fork_share, 2)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.fork_turn, 1)).performScrollTo().performClick()
            size(27).assertIsDisplayed()
            rule.runOnIdle { assertTrue(answers.isEmpty()) }
            if (confirm) rule.onNodeWithText(activity.getString(R.string.fork_share, 1)).performClick()
            else rule.onNode(hasText(activity.getString(R.string.fork_cancel)) and hasAnyAncestor(isDialog())).performClick()
            rule.runOnIdle {
                if (confirm) assertEquals(prefix.drop(2), review.resolve(answers.single()))
                else assertNull(answers.single())
            }
        } finally { controller.pause().stop().destroy() }
    }
}
