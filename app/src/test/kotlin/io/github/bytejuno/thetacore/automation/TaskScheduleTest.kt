package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.provider.ModelRef
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TaskScheduleTest {
    private fun cron(expression: String, zone: String = "UTC") =
        TaskSchedule(ScheduleKind.CRON, zone, "09:00", cron = expression)
    private fun TaskSchedule.following(start: String) = next(Instant.parse(start))?.toString()

    @Test fun multiWeekdaySchedulesAndIntervalHaveStrictlyFuturePreviews() {
        val days = TaskSchedule(ScheduleKind.WEEKLY, "Asia/Shanghai", "08:20", weekdays = setOf(1, 3, 5))
        assertEquals(listOf("2026-12-02 08:20 Asia/Shanghai", "2026-12-04 08:20 Asia/Shanghai",
            "2026-12-07 08:20 Asia/Shanghai"), days.preview(Instant.parse("2026-11-30T00:20:00Z")))
        val interval = TaskSchedule(ScheduleKind.INTERVAL, "America/New_York", "09:00", intervalMinutes = 5)
        assertEquals("2026-03-08T07:02:07Z", interval.following("2026-03-08T06:57:07Z"))
        assertNull(scheduleFromFields("WEEKLY", "UTC", "10:30", "", emptyList(), "", ""))
        for (value in listOf("", "4", "10081", "５００.３", "-50")) {
            assertNull(scheduleFromFields("INTERVAL", "UTC", "09:00", "", listOf(1), value, ""))
        }
    }

    @Test fun cronSupportsListsStepsSundayAliasesAndRestrictedDateOrWeekday() {
        val friday = "2026-12-04T17:45:39Z"
        assertEquals("2026-12-07T09:00:00Z", cron("*/15 9-17 * * 1-5").following(friday))
        assertEquals("2026-12-04T18:05:00Z", cron("5,35 12-18/2 * 10-12 5").following(friday))
        for (day in listOf(0, 7)) assertEquals("2026-12-06T08:00:00Z", cron("0 8 * * $day").following(friday))
        assertEquals("2026-12-05T00:00:00Z", cron("0 0 5 * 1").following(friday))
        assertEquals("2026-12-07T00:00:00Z", cron("0 0 25 * 1").following(friday))
        assertEquals("2104-02-29T00:00:00Z", cron("0 0 29 2 *").following("2096-02-29T00:00:00Z"))
        assertNull(cron("0 0 30 2 *").following(friday))
    }

    @Test fun cronRejectsMalformedExpressionsAndDoesNotDuplicateDstHours() {
        for (bad in listOf("* * * *", "99 9 * * *", "*/0 * * * *", "2-1 1 * * *", "0 0 1 13 7", "1, 2 * * *",
            "* * * * 8", "1 * * * 1//2", "-1 0 1 1 1", "0 0 * * 1,2-3-4", "1".repeat(161))) {
            assertTrue(bad, runCatching { cron(bad) }.isFailure)
        }
        assertEquals("2026-03-09T06:30:00Z", cron("30 2 * * *", "America/New_York").following("2026-03-08T05:00:00Z"))
        val autumn = cron("30 1 * * *", "America/New_York")
        assertEquals("2026-11-01T05:30:00Z", autumn.following("2026-11-01T05:00:00Z"))
        assertEquals("2026-11-02T06:30:00Z", autumn.following("2026-11-01T05:30:00Z"))
    }

    @Test fun allNewSchedulesRoundTripAlongsideSingleWeekdays() = runBlocking {
        val schedules = listOf(TaskSchedule(ScheduleKind.WEEKLY, "UTC", "09:00", weekday = 2),
            TaskSchedule(ScheduleKind.WEEKLY, "UTC", "10:00", weekday = 4, weekdays = setOf(4, 6)),
            TaskSchedule(ScheduleKind.INTERVAL, "UTC", "00:00", intervalMinutes = MAX_INTERVAL_MINUTES), cron("10 8 1 * *"))
        val book = TaskBook(schedules.map { ScheduledTask(name = "run", prompt = "read", model = ModelRef("local", "model"), schedule = it) })
        val bytes = ByteArrayOutputStream()
        TaskBookSerializer.writeTo(book, bytes)
        assertEquals(book, TaskBookSerializer.readFrom(bytes.toByteArray().inputStream()))
    }
}
