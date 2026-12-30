package io.github.bytejuno.thetacore.memory

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.openTestStore
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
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
class ForgetReviewCardTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun previewsStayLocalAndPreferenceScopeChangesOnlyAfterExplicitChoice() = show(true)
    @Test fun dismissingPreviewReturnsNoReceipt() = show(false)

    private fun show(confirm: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val dir = Files.createTempDirectory("review-card").toFile()
        val store = openTestStore(dir)
        try {
            val review = runBlocking {
                store.memories.saveBlock("preferences", "orchard updates")
                val records = RelatedRecords(store.memories, BriefStore(dir), MemoryNotices()) {}
                ForgetReview("session", "run", records.preview("orchard", false), records.preview("orchard", true))
            }
            val activity = controller.get()
            val view = ComposeView(activity)
            val answers = mutableListOf<JsonObject?>()
            activity.setContentView(view)
            view.setContent { MaterialTheme { ForgetReviewCard(review) { answers.add(it) } } }
            rule.onNodeWithText("orchard updates").assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.focus_forget_preview)).performClick()
            val remove = activity.getString(R.string.focus_chat_remove)
            rule.onNodeWithText(remove).assertIsNotEnabled()
            rule.onNodeWithText(activity.getString(R.string.focus_forget_no_matches)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.focus_forget_preferences)).performClick()
            rule.onNodeWithText("orchard updates").assertExists()
            rule.onNodeWithText(remove).assertIsEnabled()
            rule.runOnIdle { assertTrue(answers.isEmpty()) }
            if (confirm) rule.onNodeWithText(remove).performClick()
            else rule.onAllNodesWithText(activity.getString(R.string.memory_cancel)).onLast().performClick()
            rule.runOnIdle {
                if (confirm) assertSame(review.preview(true), review.confirmed(answers.single()))
                else assertNull(answers.single())
            }
            assertEquals(1, store.memories.previewForget("orchard", true).blocks.size)
        } finally { controller.pause().stop().destroy(); store.close() }
    }
}
