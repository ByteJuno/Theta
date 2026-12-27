package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ChatDrawerTimeBucketsTest {
    private val zone = ZoneId.of("America/New_York")
    private val today = LocalDate.of(2026, 3, 9)
    private fun time(days: Long) = today.minusDays(days).atStartOfDay(zone).toInstant().toEpochMilli()
    private fun row(id: String, millis: Long) = SessionPreview(id, id, updatedAtMillis = millis)

    @Test fun subtitleUsesTheSameUpdateTimeAsBucketsEvenForDistinctTitles() {
        val entry = row("${time(7)}-chat", time(0))
        assertEquals("03-09 00:00", sessionDisambiguationSubtitle(entry, "Title", null, false, zone))
        assertEquals("Running · 03-09 00:00 · Work",
            sessionDisambiguationSubtitle(entry, "Title", "Work", false, zone, "Running"))
    }

    @Test fun legacySubtitleFallsBackToCreationTimeButDoesNotInventDates() {
        val legacy = SessionPreview("${time(1)}-old", "Title")
        assertEquals("03-08 00:00", sessionDisambiguationSubtitle(legacy, "Title", null, false, zone))
        assertNull(sessionDisambiguationSubtitle(legacy.copy(sessionId = "opaque"), "Title", null, false, zone))
    }

    @Test fun calendarBoundariesIncludeMidnightAndSixDaysButExcludeSevenDays() {
        val rows = listOf(row("today", time(0)), row("yesterday", time(1)), row("six", time(6)),
            row("seven", time(7)), row("thirty", time(30)))
        val result = bucketSessionsByTime(rows.reversed(), time(0) + 3600000, zone)
        assertEquals(DrawerTimeBucket.entries, result.keys.toList())
        assertEquals(listOf(rows[0]), result[DrawerTimeBucket.TODAY])
        assertEquals(listOf(rows[1], rows[2]), result[DrawerTimeBucket.RECENT])
        assertEquals(listOf(rows[3], rows[4]), result[DrawerTimeBucket.EARLIER])
        assertEquals(DrawerTimeBucket.RECENT, bucketSessionsByTime(listOf(row("before", time(0)-1)), time(0), zone).keys.single())
        assertEquals(DrawerTimeBucket.EARLIER, bucketSessionsByTime(listOf(row("before-six", time(6)-1)), time(0), zone).keys.single())
    }

    @Test fun timezoneAndStableOrderUseUpdatesRatherThanCreationIds() {
        val now = java.time.Instant.parse("2026-12-08T03:00:00Z").toEpochMilli()
        val updated = java.time.Instant.parse("2026-12-07T23:00:00Z").toEpochMilli()
        val first = row("1-old", updated)
        val second = row("9-new", updated)
        assertEquals(listOf(first, second), bucketSessionsByTime(listOf(first, second), now, zone)[DrawerTimeBucket.TODAY])
        assertEquals(listOf(first, second), bucketSessionsByTime(listOf(first, second), now, ZoneId.of("UTC"))[DrawerTimeBucket.RECENT])
        val legacy = SessionPreview("invalid", null)
        assertEquals(listOf(legacy), bucketSessionsByTime(listOf(legacy), now, zone)[DrawerTimeBucket.EARLIER])
        assertEquals(updated, sessionUpdatedMillis(SessionPreview("$updated-legacy", null)))
    }

    @Test fun searchMatchesTitlePreviewFolderAndIgnoresCaseAndSurroundingSpaces() {
        val groups = listOf(SessionGroup("folder", "Research", 0, 0))
        val row = SessionPreview("one", "Preview needle", "Custom title", groupId = "folder")
        for (query in listOf("TITLE", "needle", " research ", "")) {
            assertEquals(listOf(row), filterDrawerSessions(listOf(row), query, groups))
        }
        assertTrue(filterDrawerSessions(listOf(row), "missing", groups).isEmpty())
    }

    @Test fun parallelChatsStayInsideTheirGroupsAndSortRunningFirstWithoutDuplicates() {
        val groups = listOf(SessionGroup("folder", "Work", 0, 0))
        val first = row("a", time(3)).copy(groupId = "folder", pinned = false)
        val groupPinned = row("a-pinned", time(1)).copy(groupId = "folder", pinned = true)
        val second = row("b", time(1)).copy(pinned = true)
        val rows = listOf(first, groupPinned, row("idle", time(0)), second)
        fun sections(ids: Set<String>, query: String = "") =
            drawerSessionSections(rows, groups, query, time(0), zone, ids)

        val both = sections(setOf("a", "b", "not-loaded"))
        // Running grouped chat stays inside its "Work" folder and floats above pinned idle peers.
        val work = both.first()
        assertEquals("Work", work.title)
        assertEquals("folder", work.groupId)
        assertEquals(1, work.runningCount)
        assertEquals(listOf(first, groupPinned), work.sessions)
        // Running pinned ungrouped chat stays in Pinned with runningCount = 1.
        val pinned = both.single { it.pinned }
        assertEquals(1, pinned.runningCount)
        assertEquals(listOf(second), pinned.sessions)
        assertEquals(4, both.flatMap { it.sessions }.size)

        // Query filtering keeps group ownership and running counts accurate.
        val workSearch = sections(setOf("a", "b"), "work").single()
        assertEquals("Work", workSearch.title)
        assertEquals(1, workSearch.runningCount)
        assertEquals(listOf(first, groupPinned), workSearch.sessions)
        assertTrue(sections(setOf("a"), "idle").all { it.runningCount == 0 })

        // After completion, pinned sorts back ahead of unpinned inside Work.
        val finished = sections(emptySet())
        assertEquals("Work", finished.first().title)
        assertEquals(0, finished.first().runningCount)
        assertEquals(listOf(groupPinned, first), finished.first().sessions)
        assertEquals(listOf(second), finished.single { it.pinned }.sessions)
    }

    @Test fun foldersAndPinsAreRetainedWithoutDuplicatingRows() {
        val groups = listOf(SessionGroup("folder", "Work", 0, 0))
        val folder = row("folder-row", time(0)).copy(groupId = "folder", pinned = true)
        val pinned = row("pinned", time(30)).copy(pinned = true)
        val loose = row("loose", time(1))
        val sections = drawerSessionSections(listOf(folder, pinned, loose), groups, "", time(0), zone)
        assertEquals("Work", sections[0].title)
        assertTrue(sections[1].pinned)
        assertEquals(DrawerTimeBucket.RECENT, sections[2].bucket)
        assertEquals(listOf(folder, pinned, loose), sections.flatMap { it.sessions })
    }
}
