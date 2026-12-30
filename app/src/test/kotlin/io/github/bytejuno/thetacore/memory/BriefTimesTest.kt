package io.github.bytejuno.thetacore.memory

import android.app.Application
import io.github.bytejuno.thetacore.calendar.Appointment
import io.github.bytejuno.thetacore.notification.RecentNotification
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val hourMs = 3_600_000L
private val local = ZoneId.of("Asia/Shanghai")
private val morning = Instant.parse("2026-12-30T00:00:00Z").toEpochMilli()
private val compare = BriefPolicy(enabled = true, sources = setOf(BriefSource.CALENDAR, BriefSource.NOTIFICATION),
    topics = listOf("行程"), compareTimes = true)
private val appointment = Appointment(9, 8, "行程评审", morning + hourMs, morning + 2 * hourMs,
    local.id, location = "PRIVATE_LOCATION", description = "PRIVATE_NOTES")
private val notice = RecentNotification("org.example", "通知", "行程 今天 09:30–11:00", "PRIVATE_BODY", morning, null)
private val calendarItem = compare.calendarSignal(appointment, local)
private val noticeItem = compare.notificationSignal(notice, local)
private val pair = listOf(calendarItem, noticeItem)

class BriefTimesTest {
    @Test fun postingDateResolvesAcrossMidnightAndNeverUsesThePostingTimeAsTheEvent() {
        val yesterday = morning - 9 * hourMs
        val expected = BriefWindow(morning + hourMs, morning + 2 * hourMs)
        for (title in listOf("明天 9:00-10:00", "明日 09：00 至 10：00", "Tomorrow at 09:00 – 10:00", "2026-12-30 09:00~10:00")) {
            assertEquals(title, expected, titleWindow(title, yesterday, local))
        }
        assertNull(titleWindow("行程提醒", morning + hourMs, local))
        assertNull(compare.notificationSignal(notice.copy(appName = "今天 09:00–10:00", title = "行程"), local).window)
    }

    @Test fun skipsAmbiguousRangesInvalidDatesAndDstGapsOrFolds() {
        val ny = ZoneId.of("America/New_York")
        for (title in listOf("9:00-10:00", "Today 09:00-09:00", "today 23:00-01:00",
            "今天 12:60-13:00", "明天 15:00-16:00 和 17:00-18:00", "2026-02-30 08:00-10:00",
            "2026-03-08 02:15-03:00", "2026-11-01 01:30-02:30", "Today 09:00-10:00 PM",
            "明日 9:00–10:00 UTC", "Today 9:00-10:00 +08", "已取消 今天 09:00-10:00", "Today 09:00-10:00" + "x".repeat(281))) {
            assertNull(title, titleWindow(title, morning, ny))
        }
    }

    @Test fun onlyAfterOptInAndWithBothSourcesDoesADatedPairCarryRanges() {
        val old = BriefBook(compare.copy(compareTimes = false)).encode().replace(",\"compareTimes\":false", "")
        assertFalse(BriefBook.decode(old).policy.compareTimes)
        for (policy in listOf(compare.copy(compareTimes = false),
            compare.copy(sources = setOf(BriefSource.CALENDAR)), compare.copy(sources = setOf(BriefSource.NOTIFICATION)))) {
            assertNull(policy.calendarSignal(appointment, local).window)
            assertNull(policy.notificationSignal(notice, local).window)
            val note = requireNotNull(BriefBook(policy).candidate(pair, morning))
            assertFalse(note.hasTimeMatch)
            assertTrue(note.signals.none { it.window != null })
        }
        assertNull(compare.calendarSignal(appointment.copy(allDay = true), local).window)
    }

    @Test fun ignoresAdjacentUnrelatedStaleAndSensitiveRanges() {
        val book = BriefBook(compare)
        for (other in listOf("行程 今天 08:00-09:00", "行程 今天 10:00-11:00", "行程 今天 07:30-09:30",
            "其他 今天 09:00-09:30", "行程 123456 今天 09:00-09:30")) {
            val alert = compare.notificationSignal(notice.copy(title = other), local)
            val note = requireNotNull(book.candidate(listOf(calendarItem, alert), morning))
            assertFalse(other, note.hasTimeMatch)
            assertTrue(note.signals.none { it.window != null })
        }
    }

    @Test fun overlappingTimeWinsAndTheTwoRangesStayTogetherWithRepeatedTitles() {
        val early = compare.calendarSignal(appointment.copy(start = morning, end = morning + hourMs), local)
        val other = listOf(BriefSignal(BriefSource.NOTIFICATION, morning, "Other"),
            BriefSignal(BriefSource.CALENDAR, morning + 1, "Other meeting"))
        val book = BriefBook(compare.copy(topics = listOf("Other", "行程")))
        val note = requireNotNull(book.candidate(other + listOf(early) + pair, morning))
        assertTrue(note.hasTimeMatch)
        assertEquals(pair, note.signals.take(2))
        assertNull(note.signals.last().window)
        val saved = book.copy(notes = listOf(note))
        assertEquals(saved, BriefBook.decode(saved.encode()))
        assertNull(saved.candidate(pair, morning))
        assertTrue(note.reference().contains("2026-12-30T01:30:00Z/2026-12-30T03:00:00Z"))
        assertTrue(saved.encode(export = true).contains("endMs"))
        assertFalse(saved.encode(export = true).contains("PRIVATE_"))
    }

    @Test fun defaultModeKeepsOneExcerptPerTitleAndNoTimingFields() {
        val book = BriefBook(compare.copy(compareTimes = false))
        val repeat = calendarItem.copy(time = morning + 4 * hourMs)
        val note = requireNotNull(book.candidate(pair + repeat, morning))
        assertEquals(2, note.signals.size)
        assertFalse(note.hasTimeMatch)
        assertFalse(note.json().containsKey("possibleOverlap"))
        assertFalse(note.json().toString().contains("endMs"))
    }

    @Test fun requiresLiveCounterpartAndNeverRevivesAnIgnoredSource() {
        val first = requireNotNull(BriefBook(compare).candidate(listOf(calendarItem), morning))
        val book = BriefBook(compare, notes = listOf(first))
        assertTrue(requireNotNull(book.candidate(pair, morning)).hasTimeMatch)
        assertFalse(requireNotNull(book.candidate(listOf(noticeItem), morning)).hasTimeMatch)
        val ignored = book.copy(notes = listOf(first.copy(status = BriefStatus.IGNORED)))
        assertEquals(listOf(noticeItem.copy(window = null)), ignored.candidate(pair, morning)?.signals)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class BriefTimeStoreTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun historyOnlyDoesNotContactModelAndOldAndRevokedSourcesAreExcluded() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(compare.copy(showOnHome = false))
        val note = requireNotNull(store.generate(morning, local, { pair }) { error("offline") })
        assertTrue(note.hasTimeMatch)
        assertEquals(BriefStatus.ARCHIVED, note.status)
        assertNull(store.read().homeNote(morning, local))
        store.configure(compare.copy(sources = setOf(BriefSource.CALENDAR), compareTimes = false))
        assertTrue(store.read().visible().isEmpty())
    }

    @Test fun searchGetsOnlyTheTopicAndTheMatchedSourcesSurviveTruncation() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(compare.copy(sources = compare.sources + BriefSource.WEB, model = true))
        var prompt = ""
        val note = requireNotNull(store.generate(morning, local, { pair }, research = { topic ->
            assertEquals("行程", topic)
            List(3) { BriefSignal(BriefSource.WEB, morning, "reference", "https://example.com/" + it) }
        }) { prompt = it; "Please check" })
        assertTrue(prompt.contains("\"possibleOverlap\":true"))
        assertTrue(prompt.contains("\"endMs\""))
        assertFalse(prompt.contains("PRIVATE_"))
        assertEquals(pair, note.signals.take(2))
        assertEquals(5, note.signals.size)
    }

    @Test fun deniedOrForgottenItemsCannotContributeTimeInformation() = runBlocking {
        for (denied in listOf(true, false)) {
            val store = BriefStore(dir.newFolder())
            store.configure(compare)
            val note = requireNotNull(store.generate(morning, local, { pair },
                allowed = { !denied || it != BriefSource.NOTIFICATION },
                suppresses = { !denied && it == noticeItem.text }) { error("offline") })
            assertEquals(listOf(calendarItem.copy(window = null)), note.signals)
            assertFalse(store.read().encode().contains("endMs"))
        }
    }
}
