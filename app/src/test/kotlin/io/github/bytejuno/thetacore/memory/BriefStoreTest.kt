package io.github.bytejuno.thetacore.memory

import android.app.Application
import io.github.bytejuno.thetacore.chat.references
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val now = Instant.parse("2026-12-29T10:00:00Z").toEpochMilli()
private const val hour = 3_600_000L
private val zone = ZoneId.of("UTC")
private val policy = BriefPolicy(true, BriefSource.entries.toSet() - BriefSource.WEB, listOf("release", "Trip"))
private val chat = BriefSignal(BriefSource.CHAT, now, "Plan a trip")
private val schedule = BriefSignal(BriefSource.CALENDAR, now + hour, "Trip briefing")
private val notification = BriefSignal(BriefSource.NOTIFICATION, now - hour, "Release complete")
private val sample = listOf(chat, notification, schedule)

class BriefPolicyTest {
    @Test fun noSourceOrNoOptInMeansNoWork() {
        assertFalse(BriefBook().canRun(now, zone))
        assertFalse(BriefBook(BriefPolicy(enabled = true)).canRun(now, zone))
        assertFalse(BriefBook(policy.copy(enabled = false)).canRun(now, zone))
        assertThrows(IllegalArgumentException::class.java) { policy.copy(start = 20, stop = 20) }
        assertThrows(IllegalArgumentException::class.java) { policy.copy(budget = 0) }
        assertThrows(IllegalArgumentException::class.java) { policy.copy(preference = "password: nope") }
    }

    @Test fun oldBooksKeepHomeDeliveryAndNewPreferenceRoundTrips() {
        val old = BriefBook(policy)
        val legacy = old.encode().replace(",\"showOnHome\":true", "")
        assertFalse(legacy.contains("showOnHome"))
        assertEquals(old, BriefBook.decode(legacy))
        val quiet = old.copy(policy = policy.copy(showOnHome = false))
        assertEquals(quiet, BriefBook.decode(quiet.encode()))
        assertTrue(quiet.encode(export = true).contains("\"showOnHome\":false"))
    }

    @Test fun activeHoursAndDailyBoundaryUseLocalZone() {
        val overnight = policy.copy(start = 21, stop = 7)
        assertTrue(overnight.active(21))
        assertTrue(overnight.active(0))
        assertFalse(overnight.active(7))
        assertFalse(overnight.active(20))
        val book = BriefBook(policy, day = "2026-12-29", last = now, used = 1)
        assertFalse(book.canRun(now + 4 * hour, zone))
        assertTrue(book.canRun(now + 24 * hour, zone))
        assertFalse(book.canRun(now + 24 * hour, ZoneId.of("America/Los_Angeles")))
    }

    @Test fun crossSourceTopicWinsAndSecretStaleAndFutureRecordsAreSkipped() {
        val extra = listOf(chat.copy(text = "Trip password"), chat.copy(text = "Trip 123456"),
            chat.copy(text = "Trip cancelled", time = now - 25 * hour), notification.copy(time = now + hour),
            schedule.copy(time = now + 30 * hour), chat.copy(text = "Other"))
        val book = BriefBook(policy)
        val note = requireNotNull(book.candidate(sample + extra, now))
        assertEquals("Trip", note.topic)
        assertEquals(listOf(chat, schedule), note.signals)
        assertNull(book.candidate(extra, now))
        assertEquals("release", book.copy(notes = listOf(note)).candidate(sample, now)?.topic)
        assertTrue(book.copy(notes = listOf(note)).copy(policy = policy.copy(sources = setOf(BriefSource.CHAT))).visible().isEmpty())
    }

    @Test fun excerptLimitAndUnicodeRoundTrip() {
        val book = BriefBook(policy.copy(topics = emptyList()))
        val note = requireNotNull(book.candidate(List(30) { chat.copy(text = "x".repeat(278) + it + "😊") }, now))
        assertEquals(6, note.signals.size)
        assertTrue(note.signals.all { it.text.length <= 280 && !it.text.last().isHighSurrogate() })
        val saved = book.copy(notes = listOf(note))
        assertEquals(saved, BriefBook.decode(saved.encode()))
        assertFalse(saved.encode(true).contains("digest"))
        assertTrue(saved.encode(true).contains("signals"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class BriefStoreTest {
    @get:Rule val dir = TemporaryFolder()
    private suspend fun BriefStore.check(time: Long, items: List<BriefSignal> = sample) =
        generate(time, zone, { items }) { throw AssertionError("Local mode must not call the model") }

    @Test fun historyOnlyStillGeneratesAndKeepsNotesAfterHomeDeliveryReturns() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(showOnHome = false))
        val saved = requireNotNull(store.check(now))
        assertEquals(BriefStatus.ARCHIVED, saved.status)
        val disk = BriefStore(dir.root)
        val book = disk.read()
        assertEquals(1, book.used)
        assertEquals(listOf(saved), book.visible())
        assertNull(book.homeNote(now, zone))
        assertTrue(book.encode(export = true).contains(saved.id))
        disk.configure(book.policy.copy(showOnHome = true))
        assertEquals(listOf(saved), disk.read().visible())
        assertNull(disk.read().homeNote(now, zone))
    }

    @Test fun staleHomeActionsCannotChangeQuietBriefings() = runBlocking {
        val store = BriefStore(dir.root)
        val active = policy.copy(start = 0, stop = 23)
        val instant = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).withHour(10).toInstant().toEpochMilli()
        store.configure(active)
        val note = requireNotNull(store.check(instant, sample.map { it.copy(time = instant) }))
        val before = store.read()
        assertEquals(note, before.homeNote(instant, ZoneId.systemDefault()))
        store.configure(active.copy(showOnHome = false))
        assertFalse(store.respond(note, BriefStatus.IGNORED, instant))
        assertFalse(store.respond(note, BriefStatus.OPENED, instant))
        assertEquals(0L, store.read().mutedUntil)
        assertEquals(listOf(note), store.read().visible())
    }

    @Test fun colorMemoryIsOptInAndOldBooksHaveNoScanMarker() = runBlocking {
        val store = BriefStore(dir.root)
        val saved = BriefBook(BriefPolicy(true, setOf(BriefSource.CHAT)))
        val legacy = saved.encode().replace("\"lastColorScan\":0,", "")
        assertFalse(legacy.contains("lastColorScan"))
        assertEquals(saved, BriefBook.decode(legacy))
        store.configure(saved.policy)
        assertNull(store.generate(now, zone, { input ->
            assertFalse(BriefSource.COLOROS in input.sources)
            listOf(chat.copy(source = BriefSource.COLOROS))
        }, allowed = { assertNotEquals(BriefSource.COLOROS, it); true }) { error("offline") })
        assertEquals(0L, store.read().lastColorScan)
    }

    @Test fun emptyScansRespectSixHoursAcrossRestartsAndDoNotSpendBudget() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(sources = setOf(BriefSource.COLOROS), budget = 4))
        var scans = 0
        suspend fun check(time: Long) = BriefStore(dir.root).generate(time, zone, { input ->
            if (BriefSource.COLOROS in input.sources) scans++
            emptyList()
        }) { error("offline") }
        assertNull(check(now))
        assertNull(check(now + 6 * hour - 1))
        assertEquals(1, scans)
        assertNull(check(now + 6 * hour))
        assertEquals(2, scans)
        val book = BriefStore(dir.root).read()
        assertEquals(0, book.used)
        assertFalse(book.encode(export = true).contains("lastColorScan"))
    }

    @Test fun unavailablePluginDoesNotBlockChatOrReserveScan() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy)
        val brief = store.generate(now, zone, { input ->
            assertFalse(BriefSource.COLOROS in input.sources)
            listOf(chat, chat.copy(source = BriefSource.COLOROS))
        }, allowed = { it != BriefSource.COLOROS }) { error("offline") }
        assertEquals(listOf(chat), brief?.signals)
        assertEquals(0L, store.read().lastColorScan)
    }

    @Test fun revokedSummariesCannotEnterPromptOrCommit() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(sources = setOf(BriefSource.COLOROS), model = true, budget = 4))
        var permitted = true
        val row = chat.copy(source = BriefSource.COLOROS)
        assertNull(store.generate(now, zone, { permitted = false; listOf(row) }, allowed = { permitted }) {
            error("revoked before model")
        })
        permitted = true
        var sent = false
        assertNull(store.generate(now + 6 * hour, zone, { listOf(row) }, allowed = { permitted }) { prompt ->
            assertTrue(prompt.contains(row.text))
            sent = true
            permitted = false
            "summary"
        })
        assertTrue(sent)
        assertTrue(store.read().notes.isEmpty())
    }

    @Test fun repeatedSummariesAreNotReusedAndDisablingHidesExistingReferences() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(budget = 4))
        val row = chat.copy(source = BriefSource.COLOROS)
        val first = store.check(now, listOf(row, row.copy(text = "Trip 123456")))
        assertEquals(listOf(row), first?.signals)
        assertNull(store.check(now + 6 * hour, listOf(row.copy(time = now + 6 * hour))))
        assertEquals(1, store.read().visible().size)
        store.configure(policy.copy(sources = setOf(BriefSource.CHAT)))
        assertTrue(store.read().visible().isEmpty())
        assertEquals(1, store.read().notes.size)
    }

    @Test fun disabledModeSkipsCollectionAndRepeatsDoNotConsumeBudget() = runBlocking {
        val store = BriefStore(dir.root)
        assertNull(store.generate(now, zone, { error("disabled") }) { error("disabled") })
        store.configure(policy.copy(budget = 3))
        val note = requireNotNull(store.check(now, listOf(chat)))
        assertNull(store.check(now + 2 * hour))
        assertNull(store.check(now + 3 * hour, listOf(chat)))
        assertEquals(1, store.read().used)
        assertEquals(store.read(), BriefStore(dir.root).read())
        assertTrue(note.reference().contains(chat.text))
        store.mark(note.id, BriefStatus.IGNORED, now + hour)
        assertNull(store.check(now + 24 * hour, listOf(chat.copy(time = now + 24 * hour, text = "Trip tomorrow"))))
        assertTrue(store.read().visible().isEmpty())
    }

    @Test fun removeTopicClearsArchivedAndIgnoredNotesAndKeepsOtherTopics() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(topics = listOf("Trip", "TRIP", "Trip reports", "release"), budget = 4))
        val first = requireNotNull(store.check(now, listOf(chat)))
        store.mark(first.id, BriefStatus.ARCHIVED, now)
        val second = requireNotNull(store.check(now + 3 * hour, listOf(chat.copy(time = now + 3 * hour, text = "Trip booked"))))
        val other = requireNotNull(store.check(now + 6 * hour, listOf(notification)))
        val reference = store.references("Trip booked").single()
        store.mark(second.id, BriefStatus.IGNORED, now + 6 * hour)

        val plan = store.read().topicRemovals().single { it.title == "Trip" }
        assertEquals(setOf(first.id, second.id), plan.briefingIds)
        assertFalse(plan.pausesUpdates)
        assertTrue(store.removeTopic(plan))
        val saved = BriefStore(dir.root).read()
        assertEquals(listOf("Trip reports", "release"), saved.policy.topics)
        assertEquals(listOf(other), saved.notes)
        assertTrue(saved.policy.enabled)
        assertEquals(3, saved.used)
        assertEquals(now + 30 * hour, saved.mutedUntil)
        assertTrue(store.references("Trip booked").isEmpty())
        try { reference.load(); fail("Removed briefing must not load") } catch (_: IllegalStateException) { }
    }

    @Test fun lastTrackedTopicPausesUpdatesAndDiscardsAnInflightBriefing() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(topics = listOf("Trip"), model = true))
        val draft = store.generate(now, zone, { sample }) {
            val plan = store.read().topicRemovals().single()
            assertTrue(plan.pausesUpdates)
            assertTrue(store.removeTopic(plan))
            "Late summary"
        }
        assertNull(draft)
        val saved = BriefStore(dir.root).read()
        assertTrue(saved.notes.isEmpty())
        assertTrue(saved.policy.topics.isEmpty())
        assertFalse(saved.policy.enabled)
        assertEquals(policy.sources, saved.policy.sources)
        assertEquals(1, saved.used)
        assertNull(store.generate(now + 24 * hour, zone, { error("paused") }) { error("paused") })
    }

    @Test fun staleRemovalRequiresReviewAndHistoryOnlyRemovalKeepsTheSchedule() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(budget = 3))
        val first = requireNotNull(store.check(now, listOf(chat)))
        val plan = requireNotNull(store.read().topicRemoval("Trip"))
        requireNotNull(store.check(now + 3 * hour, listOf(chat.copy(time = now + 3 * hour, text = "Trip booked"))))
        assertFalse(store.removeTopic(plan))
        assertEquals(2, store.read().notes.size)
        assertTrue(store.read().notes.any { it.id == first.id })

        store.configure(policy.copy(topics = listOf("release")))
        val history = requireNotNull(store.read().topicRemoval("trip"))
        assertTrue(history.savedTopicNames.isEmpty())
        assertFalse(history.pausesUpdates)
        assertTrue(store.removeTopic(history))
        assertTrue(store.read().notes.isEmpty())
        assertTrue(store.read().policy.enabled)
        assertEquals(listOf("release"), store.read().policy.topics)
    }

    @Test fun relatedForgetMatchesBriefExcerptsAndDoesNotApplyStalePreview() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(budget = 4, preference = "Trip summaries in Chinese"))
        val note = requireNotNull(store.check(now))
        val beforeArchive = store.read().previewForget("briefing", false)
        assertEquals(listOf(note), beforeArchive.notes)
        store.mark(note.id, BriefStatus.ARCHIVED, now)
        assertFalse(store.forgetMatches(beforeArchive) { error("No writes on a stale preview") })
        val plan = store.read().previewForget("Trip", false)
        assertEquals(listOf("Trip"), plan.topics)
        assertNull(plan.preference)
        assertFalse(store.forgetMatches(plan) { false })
        assertEquals(1, store.read().notes.size)
        assertTrue(store.forgetMatches(plan) { true })
        assertTrue(store.read().notes.isEmpty())
        assertEquals(listOf("release"), store.read().policy.topics)
        assertEquals("Trip summaries in Chinese", store.read().policy.preference)
        val prefs = store.read().previewForget("trip", true)
        assertTrue(store.forgetMatches(prefs) { true })
        assertEquals("", BriefStore(dir.root).read().policy.preference)
    }

    @Test fun relatedForgetInvalidatesInflightWorkAndEnforcesSuppressionForAllTopics() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(topics = emptyList(), model = true))
        val result = store.generate(now, zone, { sample }) {
            val plan = store.read().previewForget("Trip", false)
            assertTrue(plan.notes.isEmpty())
            assertTrue(store.forgetMatches(plan) { true })
            "Old trip"
        }
        assertNull(result)
        assertTrue(store.read().notes.isEmpty())
        store.configure(policy.copy(topics = emptyList()))
        val time = now + 24 * hour
        assertNull(store.generate(time, zone, { listOf(chat.copy(time = time)) }, suppresses = { it == chat.text }) {
            error("No model call")
        })
        assertEquals(1, store.read().used)
    }

    @Test fun policyChangeDuringCollectionPreventsModelCall() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(model = true))
        val result = store.generate(now, zone, { store.configure(BriefPolicy()); sample }) { error("revoked") }
        assertNull(result)
        assertEquals(0, store.read().used)
    }

    @Test fun forgetWhileGeneratingCannotRestoreTheNote() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(model = true))
        val result = store.generate(now, zone, { sample }) { prompt ->
            assertTrue(prompt.contains(chat.text))
            assertFalse(prompt.contains(notification.text))
            store.forget()
            "Late response"
        }
        assertNull(result)
        assertTrue(store.read().notes.isEmpty())
        assertFalse(store.read().policy.enabled)
        assertFalse(BriefStore(dir.root).read().encode().contains(chat.text))
    }

    @Test fun concurrentChecksShareOneSlotAndModelErrorsFallBackLocally() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(model = true))
        var requests = 0
        val notes = List(5) {
            async { store.generate(now, zone, { sample }) { requests++; error("transport") } }
        }.awaitAll().filterNotNull()
        assertEquals(1, requests)
        val note = notes.single()
        assertTrue(note.summary.isEmpty())
        store.mark(note.id, BriefStatus.ARCHIVED, now)
        assertEquals(BriefStatus.ARCHIVED, store.read().visible().single().status)
        store.forget(note.id)
        assertTrue(store.read().notes.isEmpty())
        assertEquals(1, store.read().used)
    }

    @Test fun researchUsesOnlyTypedTopicsReservesFirstDeduplicatesAndRotatesAcrossRestarts() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(sources = setOf(BriefSource.WEB), budget = 4, preference = "stay private"))
        val source = BriefSignal(BriefSource.WEB, now, "Public result", "https://example.org/news")
        val queries = mutableListOf<String>()
        suspend fun check(hourOffset: Int) = BriefStore(dir.root).generate(now + hourOffset * hour, zone,
            { sample }, research = {
                queries.add(it)
                assertEquals(queries.size, BriefStore(dir.root).read().used)
                listOf(source, source, source.copy(url = "file:///private"), chat)
            }) { error("no model") }
        val note = requireNotNull(check(0))
        assertEquals(listOf(source), note.signals)
        assertTrue(note.reference().contains(source.url))
        assertNull(check(1))
        assertNull(check(3))
        assertEquals(listOf("release", "Trip"), queries)
        val active = BriefStore(dir.root)
        val choice = active.references("PUBLIC").single()
        assertEquals(note.reference(), choice.load())
        active.configure(BriefPolicy())
        assertTrue(active.references("").isEmpty())
        try { choice.load(); fail() } catch (_: IllegalStateException) { }
    }

    @Test fun noSearchWithoutExplicitTopicAndNoModelAfterRevocation() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(topics = emptyList(), sources = setOf(BriefSource.WEB)))
        assertNull(store.generate(now, zone, { sample }, research = { throw AssertionError() }) { error("no model") })
        store.configure(policy.copy(model = true, sources = policy.sources + BriefSource.WEB))
        var allowed = true
        val result = store.generate(now, zone, { sample }, research = {
            assertEquals("Trip", it)
            allowed = false
            emptyList()
        }, allowed = { it != BriefSource.CALENDAR || allowed }) { throw AssertionError() }
        assertNull(result)
        assertEquals(1, store.read().used)
    }

    private suspend fun twiceIgnored(): BriefStore {
        val store = BriefStore(dir.root)
        store.configure(BriefPolicy(true, setOf(BriefSource.CHAT, BriefSource.NOTIFICATION), listOf("Trip")))
        for (day in 2 downTo 1) {
            val time = now - day * 24 * hour
            val note = requireNotNull(store.check(time, listOf(chat.copy(time = time, text = "Trip $day"))))
            store.mark(note.id, BriefStatus.IGNORED, time)
        }
        return BriefStore(dir.root)
    }

    @Test fun repeatedIgnoresSkipBackgroundSearchAndDoNotSpendBudget() = runBlocking {
        val store = twiceIgnored()
        store.configure(policy.copy(sources = setOf(BriefSource.WEB, BriefSource.NOTIFICATION),
            topics = listOf("TRIP"), model = true))
        val before = store.read()
        assertTrue(before.repeatedlyIgnored(" trip "))
        assertNull(store.generate(now, zone, { listOf(notification.copy(text = "Trip update")) },
            research = { error("ignored search") }) { error("ignored model") })
        assertEquals(before, store.read())
        store.configure(before.policy.copy(topics = listOf("Trip", "Release")))
        val calls = mutableListOf<String>()
        assertNull(store.generate(now, zone, { emptyList() }, research = { calls.add(it); emptyList() }) { error("no data") })
        assertEquals(listOf("Release"), calls)
    }

    @Test fun onlyFreshPermittedUserTextCanResumeAutomaticChecks() = runBlocking {
        val store = twiceIgnored()
        val prior = store.read()
        val alert = notification.copy(text = "Trip update")
        assertNull(store.check(now, listOf(alert, chat.copy(text = "Trip 1"), chat.copy(text = "Trip 123456"))))
        assertNull(store.generate(now, zone, { listOf(alert, chat) }, allowed = { it != BriefSource.CHAT }) { error("no model") })
        assertNull(store.generate(now, zone, { listOf(alert, chat) }, suppresses = { it == chat.text }) { error("no model") })
        assertEquals(prior, store.read())
        val new = requireNotNull(store.check(now, listOf(chat, alert)))
        assertTrue(chat in new.signals)
        assertFalse(store.read().repeatedlyIgnored("Trip"))
        store.forget(new.id)
        assertTrue(store.read().repeatedlyIgnored("Trip"))
    }

    @Test fun manualReviewPreservesGlobalPauseAndReopensTheTopic() = runBlocking {
        val store = twiceIgnored()
        val alert = notification.copy(text = "Trip update")
        assertNull(store.generate(now - 1, zone, { error("still paused") }, manual = true) { error("offline") })
        val manual = store.generate(now, zone, { listOf(alert) }, manual = true) { error("offline") }
        assertEquals(listOf(alert), manual?.signals)
        assertFalse(store.read().repeatedlyIgnored("Trip"))
        assertNull(store.generate(now + 4 * hour, zone, { error("daily limit") }, manual = true) { error("offline") })
    }

    @Test fun repeatedIgnoresAreScopedToANamedTopic() = runBlocking {
        val store = twiceIgnored()
        val saved = store.read()
        val blank = saved.copy(notes = saved.notes.map { it.copy(topic = "") })
        assertFalse(blank.repeatedlyIgnored(""))
        assertFalse(saved.copy(notes = saved.notes.take(1)).repeatedlyIgnored("Trip"))
        store.configure(policy.copy(sources = setOf(BriefSource.NOTIFICATION, BriefSource.CALENDAR)))
        val other = store.check(now, listOf(schedule, notification.copy(text = "Trip flight"), notification))
        assertEquals(listOf(notification), other?.signals)
        assertTrue(store.read().repeatedlyIgnored("Trip"))
    }

    @Test fun ignoredSignalsNeverReturnAlongsideNewInformation() {
        val old = requireNotNull(BriefBook(policy).candidate(listOf(chat), now))
        val book = BriefBook(policy, listOf(old.copy(status = BriefStatus.IGNORED)))
        assertEquals(listOf(schedule), book.candidate(listOf(chat, schedule), now)?.signals)
    }

    @Test fun failedSearchConsumesBudgetAndPreservesLocalEvidence() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(sources = policy.sources + BriefSource.WEB))
        val note = store.generate(now, zone, { sample }, research = { error("offline") }) { throw AssertionError() }
        assertEquals(listOf(chat, schedule), note?.signals)
        assertEquals(1, BriefStore(dir.root).read().used)
        assertNull(store.check(now + 4 * hour))
    }

    @Test fun cancellationDoesNotRefundAnAlreadyAttemptedRequest() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(model = true))
        try { store.generate(now, zone, { sample }) { throw CancellationException() }; fail() }
        catch (_: CancellationException) { }
        assertEquals(1, store.read().used)
        assertTrue(store.read().notes.isEmpty())
    }
}
