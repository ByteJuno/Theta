package io.github.bytejuno.thetacore.memory

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import kotlinx.coroutines.runBlocking
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class BriefCardTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun continuingPrefillsDraftOnceAndPersistsOpened() = respond(true)
    @Test fun ignoringDoesNotEditAndMutesAcrossRestart() = respond(false)

    @Test fun preferenceHidesAnAlreadyVisibleCardWithoutRemovingHistory() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val store = BriefStore(Files.createTempDirectory("brief-quiet-card").toFile())
        val now = ZonedDateTime.now()
        val time = now.toInstant().toEpochMilli()
        val policy = BriefPolicy(true, setOf(BriefSource.CHAT), start = (now.hour + 23) % 24, stop = (now.hour + 2) % 24)
        val note = runBlocking {
            store.configure(policy)
            requireNotNull(store.generate(time, now.zone, { listOf(BriefSignal(BriefSource.CHAT, time, "Trip plans")) }) { error("offline") })
        }
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply {
                setContent { MaterialTheme { HomeBriefingCard(store) { error("Unexpected draft") } } }
            })
            rule.onNodeWithText("Trip plans").assertIsDisplayed()
            runBlocking { store.configure(policy.copy(showOnHome = false)) }
            rule.waitUntil(10_000) { rule.onAllNodesWithText("Trip plans").fetchSemanticsNodes().isEmpty() }
            assertEquals(listOf(note), runBlocking { store.read().visible() })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun timeOverlapIsVisibleEvenWhenThereIsAModelSummary() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val store = BriefStore(Files.createTempDirectory("brief-times").toFile())
        val now = ZonedDateTime.now()
        val time = now.toInstant().toEpochMilli()
        val range = BriefWindow(time + 3_600_000, time + 7_200_000)
        val policy = BriefPolicy(true, setOf(BriefSource.NOTIFICATION, BriefSource.CALENDAR), model = true,
            start = (now.hour + 23) % 24, stop = (now.hour + 2) % 24, compareTimes = true)
        runBlocking {
            store.configure(policy)
            requireNotNull(store.generate(time, now.zone, { listOf(
                BriefSignal(BriefSource.CALENDAR, range.start, "Appointment", window = range),
                BriefSignal(BriefSource.NOTIFICATION, time, "Calendar reminder", window = range),
            ) }) { "Review the schedule" })
        }
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply {
                setContent { MaterialTheme { HomeBriefingCard(store) { error("unexpected draft") } } }
            })
            rule.onNodeWithText(activity.getString(R.string.focus_overlap)).assertIsDisplayed()
            rule.onNodeWithText("Review the schedule").assertIsDisplayed()
            for (label in listOf(R.string.focus_calendar, R.string.focus_notification)) {
                rule.onNodeWithText(activity.getString(R.string.focus_time_range,
                    activity.getString(label), stamp(range.start), stamp(range.end))).assertIsDisplayed()
            }
        } finally { controller.pause().stop().destroy() }
    }

    private fun respond(open: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val dir = Files.createTempDirectory("brief-card").toFile()
        val store = BriefStore(dir)
        val now = ZonedDateTime.now()
        val time = now.toInstant().toEpochMilli()
        val note = runBlocking {
            store.configure(BriefPolicy(true, setOf(BriefSource.CHAT), listOf("Trip"),
                start = (now.hour + 23) % 24, stop = (now.hour + 2) % 24))
            requireNotNull(store.generate(time, now.zone, { listOf(BriefSignal(BriefSource.CHAT, time, "Trip plans")) }, complete = { error("offline") }))
        }
        val drafts = java.util.concurrent.ConcurrentLinkedQueue<String>()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent { MaterialTheme { HomeBriefingCard(store) { drafts.add(it) } } }
            rule.onNodeWithText("Trip plans").assertIsDisplayed()
            val label = activity.getString(if (open) R.string.focus_continue else R.string.focus_ignore)
            rule.onNodeWithText(label).performClick()
            // Store publication can remove the card before respond() resumes on the UI thread.
            rule.waitUntil(10_000) {
                rule.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty() && (!open || drafts.isNotEmpty())
            }
            rule.runOnIdle {
                if (open) assertTrue(drafts.single().endsWith(note.reference())) else assertTrue(drafts.isEmpty())
            }
            val disk = runBlocking { BriefStore(dir).read() }
            assertEquals(if (open) BriefStatus.OPENED else BriefStatus.IGNORED, disk.notes.single().status)
            assertEquals(!open, disk.mutedUntil > time)
            assertFalse(runBlocking { store.respond(note, BriefStatus.OPENED, time) })
        } finally { controller.pause().stop().destroy() }
    }
}
