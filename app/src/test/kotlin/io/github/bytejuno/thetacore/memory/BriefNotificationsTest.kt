package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.notification.NotificationHistory
import io.github.bytejuno.thetacore.notification.RecentNotification
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BriefNotificationsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val now = Instant.parse("2026-12-30T10:00:00Z").toEpochMilli()
    private val zone = ZoneId.of("UTC")
    private val host = "org.example.theta"
    private val policy = BriefPolicy(true, setOf(BriefSource.NOTIFICATION), model = true)
    private var granted = true
    private val history = NotificationHistory({ granted }, true)

    private fun post(pkg: String, title: String, time: Long = now) {
        history.record(title) { RecentNotification(pkg, "Mail", title, "PRIVATE_BODY", time, null) }
    }

    @Test fun parsesExactNamesAndRejectsInvalidOrOversizedListsWithoutPartialResults() {
        assertEquals(setOf("android", "com.Example_app.a1", "org.test"), parseBriefExclusions(
            " android，com.Example_app.a1;\norg.test； android, org.test "))
        assertEquals(emptySet<String>(), parseBriefExclusions(" \n"))
        for (bad in listOf("org.*", ".org", "a.", "a..test", "app", "app.9", "a.test-n", "a." + "b".repeat(255))) {
            assertNull(bad, parseBriefExclusions("com.valid\n$bad"))
        }
        val max = (1..200).joinToString("\n") { "example.app$it" }
        assertEquals(200, parseBriefExclusions(max)?.size)
        assertNull(parseBriefExclusions("$max\norg.extra"))
    }

    @Test fun preExistingSettingsUseDefaultsButAnExplicitEmptySetSurvivesRestart() = runBlocking {
        val raw = Json.parseToJsonElement(BriefBook(policy).encode()).jsonObject
        val legacy = JsonObject(raw + ("policy" to JsonObject(raw.getValue("policy").jsonObject - "excludedNotificationPackages")))
        assertEquals(policy, BriefBook.decode(legacy.toString()).policy)
        post("com.android.systemui", "system")
        post(host, "self")
        assertTrue(policy.notificationSignals(history, host, now, zone).isEmpty())
        val directory = tmp.newFolder()
        val store = BriefStore(directory)
        store.configure(policy.copy(excludedNotificationPackages = emptySet()))
        val saved = BriefStore(directory).read().policy
        assertTrue(saved.excludedNotificationPackages.isEmpty())
        assertEquals(listOf("Mail · system"), saved.notificationSignals(history, host, now, zone).map { it.text })
    }

    @Test fun excludesBeforeLimitWithoutChangingInboxOrUsingDisplayNamesForMatching() {
        post("org.hidden.work", "Meeting", now - 1000)
        repeat(45) { post("org.hidden", "burst $it") }
        val filter = policy.copy(excludedNotificationPackages = setOf("org.hidden"))
        assertEquals(listOf("Mail · Meeting"), filter.notificationSignals(history, host, now, zone).map { it.text })
        assertEquals(45, history.recent(50, packageName = "org.hidden")!!.size)
        assertEquals(40, policy.notificationSignals(history, host, now, zone).size)
    }

    @Test fun dropsEmptyTitlesAndKeepsLatestPerAppBeforeCountingWithoutLosingDistinctEvents() {
        post("org.calendar", "Today 10:00-11:00", now - 3000)
        post("org.calendar", "Today 12:00-13:00", now - 2000)
        repeat(45) { index ->
            history.record("news$index") { RecentNotification("org.news", "News", "Update", "body", now - index, null) }
            history.record("empty$index") { RecentNotification("org.news", "News", "", "body", now - index, null) }
        }
        post("org.other", "Update", now - 1000)
        val titles = history.recentTitles(40, emptySet(), now - 5000, now)
        assertEquals(listOf("org.news", "org.other", "org.calendar", "org.calendar"), titles.map { it.packageName })
        assertEquals(now, titles.first().postedAtEpochMs)
        assertTrue(titles.all { it.text.isEmpty() })
        assertEquals("body", history.recent(1, packageName = "org.news")!!.first().text)
        val compare = policy.copy(sources = policy.sources + BriefSource.CALENDAR, compareTimes = true)
        assertEquals(2, compare.notificationSignals(history, host, now, zone).count { it.window != null })
    }

    @Test fun oversizedPasteKeepsOldTextAndBlocksSavingUntilCorrection() {
        val previous = BriefExclusionsDraft("org.previous")
        val rejected = previous.edit("x".repeat(52_001))
        assertEquals(previous.text, rejected.text)
        assertNull(rejected.packages)
        assertTrue(rejected.tooLong)
        assertEquals(setOf("org.fixed"), rejected.edit("org.fixed").packages)
    }

    @Test fun onlyActiveAllowedAndDatedTitlesReachTheBriefing() {
        history.retainDismissed(true)
        post("org.mail", "dismissed")
        history.dismiss("dismissed")
        post("org.mail", "old", now - 86_400_001)
        post("org.mail", "future", now + 1)
        post("org.mail", " ")
        post("org.mail", "current")
        assertEquals(listOf("Mail · current"), policy.notificationSignals(history, host, now, zone).map { it.text })
        assertTrue(policy.copy(enabled = false).notificationSignals(history, host, now, zone).isEmpty())
        assertTrue(policy.copy(sources = emptySet()).notificationSignals(history, host, now, zone).isEmpty())
        granted = false
        assertTrue(policy.notificationSignals(history, host, now, zone).isEmpty())
    }

    @Test fun neverSendsExclusionsBodiesOrExcludedRangesToModelOrExport() = runBlocking {
        val directory = tmp.newFolder()
        val store = BriefStore(directory)
        val filter = policy.copy(excludedNotificationPackages = setOf("org.hidden"),
            sources = policy.sources + BriefSource.CALENDAR, compareTimes = true)
        store.configure(filter)
        post("org.hidden", "PRIVATE_MEETING Today 11:00-12:00")
        val collect = { p: BriefPolicy -> p.notificationSignals(history, host, now, zone) }
        assertNull(store.generate(now, zone, { collect(it) }) { error("no allowed evidence") })
        assertEquals(0, store.read().used)
        post("org.mail", "Allowed")
        var request = ""
        val note = requireNotNull(store.generate(now, zone, { collect(it) +
            BriefSignal(BriefSource.CALENDAR, now + 3_600_000, "Appointment",
                window = BriefWindow(now + 3_600_000, now + 7_200_000))
        }) { request = it; "Summary" })
        assertFalse(note.hasTimeMatch)
        val book = BriefStore(directory).read()
        assertEquals(filter, book.policy)
        for (value in listOf(request, note.reference(), book.encode(export = true))) {
            assertTrue(value.contains("Allowed"))
            assertFalse(value.contains("org.hidden"))
            assertFalse(value.contains("PRIVATE_"))
        }
    }

    @Test fun changingExclusionsDuringModelCallRejectsThePendingResult() = runBlocking {
        val directory = tmp.newFolder()
        val store = BriefStore(directory)
        store.configure(policy)
        post("org.mail", "Visible before saving")
        val updated = policy.copy(excludedNotificationPackages = setOf("org.mail"))
        var called = false
        val result = store.generate(now, zone, { it.notificationSignals(history, host, now, zone) }) { request ->
            assertTrue(request.contains("Visible before saving"))
            called = true
            store.configure(updated)
            "Obsolete response"
        }
        assertTrue(called)
        assertNull(result)
        val book = BriefStore(directory).read()
        assertEquals(updated, book.policy)
        assertTrue(book.notes.isEmpty())
    }

    @Test fun exclusionsSavedDuringCollectionPreventStaleModelCallsAndWrites() = runBlocking {
        val store = BriefStore(tmp.newFolder())
        store.configure(policy)
        post("org.mail", "Draft")
        assertNull(store.generate(now, zone, { old ->
            val signals = old.notificationSignals(history, host, now, zone)
            store.configure(old.copy(excludedNotificationPackages = setOf("org.mail")))
            signals
        }) { error("stale request") })
        assertTrue(store.read().notes.isEmpty())
        assertEquals(0, store.read().used)
    }
}
