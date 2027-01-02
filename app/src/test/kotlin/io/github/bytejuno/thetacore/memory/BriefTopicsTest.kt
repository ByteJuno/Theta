package io.github.bytejuno.thetacore.memory

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BriefTopicsTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val time = 1767312000000L
    private val event = Brief("1", time, "春游", listOf(BriefSignal(BriefSource.CALENDAR, time, "周六 9 点在北站集合")),
        digest = "1", summary = "已确定集合时间", status = BriefStatus.ARCHIVED)
    private val note = ResearchNote("train", "备选车次", "返程可选周日傍晚的直达车。", "春游", time + 60000)
    private val initial = BriefBook(BriefPolicy(topics = listOf("春游", "学习")), listOf(event), research = listOf(note))
    private val book = mutableStateOf(initial)
    private val requested = mutableListOf<BriefTopicRemoval>()

    @Test fun exactTopicCombinesBothKindsInTimeOrderWithoutChangingVisibility() {
        val archived = event.copy(topic = "Week")
        val ignored = event.copy(id = "2", time = time + 90000, topic = "week", status = BriefStatus.IGNORED)
        val linked = note.copy(topic = " WEEK ")
        val data = BriefBook(BriefPolicy(topics = listOf("week", "Week", "empty")),
            listOf(archived, event.copy(id = "3", topic = "weekend"), ignored),
            research = listOf(note.copy(slug = "longer", topic = "weekend"), linked))
        val history = data.topicHistory(requireNotNull(data.topicRemoval("WeeK")))
        assertEquals(listOf(ignored.time, linked.time, archived.time), history.map { it.time })
        assertEquals(ignored, (history.first() as TopicEntry.Automatic).brief)
        assertEquals(linked, (history[1] as TopicEntry.Research).note)
        assertEquals(archived, (history.last() as TopicEntry.Automatic).brief)
        assertTrue(data.topicHistory(requireNotNull(data.topicRemoval("empty"))).isEmpty())
        assertTrue(data.visible().isEmpty())
    }

    private fun screen(saved: Boolean = true, block: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    ThetaTheme(systemDark = false) {
                        Column { BriefTopics(book.value, false, saved) { requested.add(it) } }
                    }
                }
            })
            block(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun reveal(text: String): SemanticsNodeInteraction {
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
        return rule.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }

    @Test fun openBothRecordsAndCloseWithoutRequestingRemoval() = screen { activity ->
        rule.onNodeWithText("春游").performClick()
        rule.onNodeWithText(activity.getString(R.string.focus_topic_history)).assertIsDisplayed()
        rule.onNodeWithText(note.title).assertIsDisplayed()
        rule.onAllNodes(hasText("春游") and hasAnyAncestor(isDialog())).assertCountEquals(1)
        rule.onNodeWithText(note.content).assertDoesNotExist()
        System.getenv("THETA_SYSTEM_UI_EVIDENCE")?.let { dir ->
            File(dir, "topic-history-zh.png").outputStream().use {
                check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        reveal(activity.getString(R.string.focus_note_expand)).performClick()
        reveal(note.content)
        reveal(activity.getString(R.string.focus_details)).performClick()
        reveal(event.signals.first().text)
        rule.onNodeWithText(activity.getString(R.string.research_close)).performClick()
        rule.onNode(isDialog()).assertDoesNotExist()
        assertTrue(requested.isEmpty())
        assertEquals(initial, book.value)
    }

    @Test fun emptyTopicsStillOfferASeparateRemovalReview() = screen { activity ->
        rule.onNodeWithText("学习").performClick()
        rule.onNodeWithText(activity.getString(R.string.focus_topic_empty)).assertIsDisplayed()
        assertTrue(requested.isEmpty())
        reveal(activity.getString(R.string.focus_remove_topic)).performClick()
        rule.waitForIdle()
        assertEquals(listOf(initial.topicRemoval("学习")), requested)
        assertEquals(initial, book.value)
    }

    @Test fun changingAReviewedNoteDismissesOldContentAndPendingEditsPreventRemoval() = screen(saved = false) { activity ->
        rule.onNodeWithText("春游").performClick()
        reveal(activity.getString(R.string.focus_note_expand)).performClick()
        reveal(note.content)
        rule.runOnIdle { book.value = initial.copy(research = emptyList()) }
        rule.onNode(isDialog()).assertDoesNotExist()
        rule.onNodeWithText("春游").performClick()
        reveal(activity.getString(R.string.focus_remove_topic)).assertIsNotEnabled()
        assertTrue(requested.isEmpty())
    }
}
