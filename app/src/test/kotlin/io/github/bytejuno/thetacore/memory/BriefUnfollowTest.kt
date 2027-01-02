package io.github.bytejuno.thetacore.memory

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.File
import java.nio.file.Files
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BriefUnfollowTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val now = ZonedDateTime.now()
    private val time = now.toInstant().toEpochMilli()
    private val policy = BriefPolicy(true, setOf(BriefSource.CHAT, BriefSource.WEB), listOf("春游"),
        start = (now.hour + 23) % 24, stop = (now.hour + 2) % 24)
    private val event = Brief("1", time, "春游", listOf(BriefSignal(BriefSource.CHAT, time, "集合时间有变")), "1")
    private val note = ResearchNote("train", "周末车次", "周六有直达车。", "春游", time)
    private val initial = BriefBook(policy, listOf(event), used = 1, last = time, revision = 7, research = listOf(note))
    private val dir = Files.createTempDirectory("brief-unfollow").toFile()

    private fun seed(book: BriefBook): BriefStore {
        File(dir, "focus-briefings.json").writeText(book.encode())
        return BriefStore(dir).also { runBlocking { assertEquals(book, it.read()) } }
    }

    @Test fun archivesOnlyPendingExactMatchesAndLeavesOtherTopicsActive() = runBlocking {
        val trip = event.copy(topic = "Trip")
        val older = trip.copy(id = "2", topic = "TRIP")
        val opened = trip.copy(id = "3", status = BriefStatus.OPENED)
        val ignored = trip.copy(id = "4", status = BriefStatus.IGNORED)
        val other = trip.copy(id = "5", topic = "Trips")
        val book = initial.copy(policy = policy.copy(topics = listOf("Trip", "trip", "Trips")),
            cursor = 2, notes = listOf(trip, older, opened, ignored, other), research = listOf(note.copy(topic = "trip")))
        val store = seed(book)
        assertTrue(store.unfollow(trip, book.revision, time))
        val saved = BriefStore(dir).read()
        assertEquals(book.copy(policy = policy.copy(topics = listOf("Trips")), cursor = 0, revision = 8,
            notes = listOf(trip.copy(status = BriefStatus.ARCHIVED), older.copy(status = BriefStatus.ARCHIVED),
                opened, ignored, other)), saved)
        assertEquals(other, saved.homeNote(time, now.zone))
        assertFalse(store.unfollow(trip, saved.revision, time))
    }

    @Test fun expiredOrReplacedPreviewCannotChangePolicy() = runBlocking {
        val store = seed(initial)
        assertFalse(store.unfollow(event, initial.revision, time + 86_400_001))
        assertFalse(store.unfollow(event.copy(id = "other"), initial.revision, time))
        val changed = store.configure(policy.copy(topics = listOf("春游", "出差")))
        assertFalse(store.unfollow(event, initial.revision, time))
        assertEquals(changed, store.read())
    }

    @Test fun untrackedAndCatchAllCardsDoNotOfferUnfollow() = runBlocking {
        assertNull(policy.withoutFollowedTopic(" "))
        val store = seed(initial.copy(policy = policy.copy(topics = emptyList())))
        assertFalse(store.unfollow(event, initial.revision, time))
        assertNull(store.read().policy.withoutFollowedTopic(event.topic))
    }

    @Test fun lastTopicRequiresConfirmationKeepsHistoryAndPausesWorkOnce() {
        val store = seed(initial)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        var pauses = 0
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply {
                setContent { ThetaTheme(systemDark = false) {
                    HomeBriefingCard(store, onPause = { pauses++ }) { error("Unexpected draft") }
                } }
            })
            val label = activity.getString(R.string.focus_unfollow)
            rule.onNodeWithText(label).assertIsDisplayed().performClick()
            rule.onNodeWithText(activity.getString(R.string.focus_last_topic_help)).assertIsDisplayed()
            System.getenv("THETA_SYSTEM_UI_EVIDENCE")?.let { dir ->
                File(dir, "unfollow-zh.png").outputStream().use {
                    check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.onNodeWithText(activity.getString(R.string.memory_cancel)).performClick()
            rule.onNode(isDialog()).assertDoesNotExist()
            assertEquals(initial, runBlocking { store.read() })
            assertEquals(0, pauses)
            rule.onNodeWithText(label).performClick()
            rule.onNodeWithText("删除").assertDoesNotExist()
            rule.onNode(hasText("取消关注") and hasAnyAncestor(isDialog())).performClick()
            rule.waitUntil(10_000) { pauses == 1 && rule.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty() }
            val saved = runBlocking { BriefStore(dir).read() }
            assertEquals(initial.copy(policy = policy.copy(enabled = false, topics = emptyList()), revision = 8,
                notes = listOf(event.copy(status = BriefStatus.ARCHIVED))), saved)
            assertEquals(2, saved.topicHistory(requireNotNull(saved.topicRemoval(event.topic))).size)
            assertFalse(saved.canRun(time + 86_400_000L, now.zone))
        } finally { controller.pause().stop().destroy() }
    }
}
