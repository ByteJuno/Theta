package io.github.bytejuno.thetacore.memory

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class FocusReviewCardTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun topicChangeDisclosesWebAndModelAndNeedsASeparateConfirmation() = show(true)
    @Test fun cancellationReturnsNoReceipt() = show(false)

    private fun show(accept: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            val policy = BriefPolicy(true, setOf(BriefSource.WEB), listOf("Rail"), "Unrelated", model = true)
            val edit = FocusChange.parse(BriefBook(policy),
                buildJsonObject { put("version", "0"); putJsonArray("topics") { add("Walking") } })
            val review = FocusReview("session", "run", edit)
            val answers = mutableListOf<JsonObject?>()
            activity.setContentView(view)
            view.setContent { MaterialTheme { FocusReviewCard(review) { answers.add(it) } } }
            rule.onNodeWithText("Rail").assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.focus_review)).performClick()
            rule.onNodeWithText("Rail").assertExists()
            rule.onNodeWithText("Walking").assertExists()
            rule.onNodeWithText("Unrelated").assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.focus_edit_web)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.focus_model_hint)).assertExists()
            rule.runOnIdle { assertTrue(answers.isEmpty()) }
            if (accept) rule.onNodeWithText(activity.getString(R.string.focus_accept)).performClick()
            else rule.onNode(hasText(activity.getString(R.string.memory_cancel)) and hasAnyAncestor(isDialog())).performClick()
            rule.runOnIdle {
                if (accept) assertTrue(review.confirmed(answers.single())) else assertNull(answers.single())
            }
        } finally { controller.pause().stop().destroy() }
    }
}
