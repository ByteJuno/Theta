package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.provider.ModelRef
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ScheduledTasksTest {
    @Test fun safeModeBlocksBeforeRestoreAndAfterLatchedRestore() = runBlocking {
        var restored = 0
        var executed = 0
        for (initial in listOf(true, false)) {
            var blocked = initial
            val outcome = runOutsideSafeMode({ blocked }, { restored++; blocked = true }) {
                executed++; ScheduledOutcome(ScheduledStatus.COMPLETE)
            }
            assertEquals(ScheduledStatus.SAFE_MODE, outcome.status)
        }
        assertEquals(1, restored)
        assertEquals(0, executed)
        assertEquals(ScheduledStatus.COMPLETE, runOutsideSafeMode({ false }, {}) {
            executed++; ScheduledOutcome(ScheduledStatus.COMPLETE)
        }.status)
        assertEquals(1, executed)
    }
    @Test fun calendarHandlesDaysWeeksZonesAndDstWithoutRepeatingOverlap() {
        fun next(schedule: TaskSchedule, after: String) = schedule.next(Instant.parse(after))?.toString()
        assertEquals("2026-12-01T01:00:00Z", next(TaskSchedule(ScheduleKind.DAILY, "Asia/Shanghai", "09:00"), "2026-11-30T01:00:00Z"))
        assertEquals("2026-12-07T01:00:00Z", next(TaskSchedule(ScheduleKind.WEEKLY, "Asia/Shanghai", "09:00", weekday = 1), "2026-11-30T01:00:00Z"))
        assertEquals("2026-11-30T15:00:00Z", next(TaskSchedule(ScheduleKind.ONCE, "Asia/Tokyo", "00:00", "2026-12-01"), "2026-11-30T14:59:59Z"))
        assertNull(next(TaskSchedule(ScheduleKind.ONCE, "UTC", "09:00", "2026-11-30"), "2026-11-30T09:00:00Z"))
        assertEquals("2026-03-08T07:30:00Z", next(TaskSchedule(ScheduleKind.DAILY, "America/New_York", "02:30"), "2026-03-08T05:00:00Z"))
        assertEquals("2026-11-02T06:30:00Z", next(TaskSchedule(ScheduleKind.DAILY, "America/New_York", "01:30"), "2026-11-01T05:30:00Z"))
    }
    private class Scheduler : TaskScheduler {
        val queued = mutableListOf<Pair<ScheduledTask, String>>()
        val cancelled = mutableListOf<String>()
        override suspend fun enqueue(task: ScheduledTask, token: String, at: Long, trial: Boolean) { queued += task to token }
        override suspend fun cancel(id: String) { cancelled += id }
    }
    private fun task() = ScheduledTask(name = "Daily", prompt = "Read headlines", model = ModelRef("provider", "model"),
        schedule = TaskSchedule(ScheduleKind.DAILY, "UTC", "09:00"))

    @Test fun persistenceDisableDeleteAndStaleOccurrenceAreAuthoritative() = runBlocking {
        val dir = Files.createTempDirectory("tasks").toFile()
        val scheduler = Scheduler()
        var now = Instant.parse("2026-11-29T08:00:00Z").toEpochMilli()
        val store = ScheduledTaskStore(dir)
        val runtime = ScheduledTasks(store, scheduler) { now }
        runtime.initialize(); runtime.save(task())
        val saved = store.read().tasks.single()
        assertEquals(saved, ScheduledTaskStore(dir).read().tasks.single())
        val token = scheduler.queued.last().second
        assertEquals(TaskClaim.Ignored, runtime.claim(saved.id, saved.revision, token, false))
        now = saved.nextAt!!
        assertTrue(runtime.claim(saved.id, saved.revision, token, false) is TaskClaim.Accepted)
        assertEquals(TaskClaim.Ignored, runtime.claim(saved.id, saved.revision, token, false))
        runtime.finish(saved.id, token, ScheduledOutcome(ScheduledStatus.COMPLETE, "Read"))
        runtime.enable(saved.id, false)
        assertTrue(saved.id in scheduler.cancelled)
        assertEquals(TaskClaim.Ignored, runtime.claim(saved.id, saved.revision, token, false))
        runtime.trial(saved.id)
        val (trial, trialToken) = scheduler.queued.last()
        assertTrue(runtime.claim(trial.id, trial.revision, trialToken, true) is TaskClaim.Accepted)
        runtime.delete(saved.id)
        assertTrue(store.read().tasks.isEmpty())
        assertNull(runtime.finish(saved.id, trialToken, ScheduledOutcome(ScheduledStatus.COMPLETE)))
        assertEquals(TaskClaim.Ignored, runtime.claim(trial.id, trial.revision, trialToken, true))
    }
    @Test fun coldRestartNeverReplaysClaimedRunAndAttentionDisablesRecurrence() = runBlocking {
        val store = ScheduledTaskStore(Files.createTempDirectory("tasks-cold").toFile())
        val scheduler = Scheduler()
        val runtime = ScheduledTasks(store, scheduler)
        runtime.initialize(); runtime.save(task()); runtime.trial(store.read().tasks.single().id)
        val (task, token) = scheduler.queued.last()
        runtime.claim(task.id, task.revision, token, true)
        runtime.bound(task.id, token, "session")
        val cold = ScheduledTasks(store, scheduler)
        cold.initialize()
        val recovered = store.read().tasks.single()
        assertEquals(ScheduledStatus.INTERRUPTED, recovered.status)
        assertEquals("session", recovered.sessionId)
        assertFalse(recovered.enabled)
        assertEquals(TaskClaim.Ignored, cold.claim(task.id, task.revision, token, true))
        cold.enable(task.id, true); cold.trial(task.id)
        val (next, newToken) = scheduler.queued.last()
        cold.claim(next.id, next.revision, newToken, true)
        assertFalse(cold.finish(next.id, newToken, ScheduledOutcome(ScheduledStatus.ATTENTION))!!.enabled)
    }
    @Test fun damagedStorageRecoversEmptyWithVisibleFlag() = runBlocking {
        val dir = Files.createTempDirectory("tasks-corrupt").toFile()
        dir.resolve("scheduled-tasks.json").writeText("{bad")
        val store = ScheduledTaskStore(dir)
        assertEquals(TaskBook(recovered = true), store.read())
    }
    @Test fun trialSurvivesColdStartOfDisabledTaskAndOldTrialCannotReplay() = runBlocking {
        val store = ScheduledTaskStore(Files.createTempDirectory("tasks-trial").toFile())
        val scheduler = Scheduler()
        val runtime = ScheduledTasks(store, scheduler)
        runtime.initialize(); runtime.save(task().copy(enabled = false))
        val saved = store.read().tasks.single()
        runtime.trial(saved.id)
        val oldToken = scheduler.queued.last().second
        runtime.trial(saved.id)
        val token = scheduler.queued.last().second
        val cold = ScheduledTasks(store, scheduler); cold.initialize()
        assertEquals(token, scheduler.queued.last().second)
        assertEquals(TaskClaim.Ignored, cold.claim(saved.id, saved.revision, oldToken, true))
        assertTrue(cold.claim(saved.id, saved.revision, token, true) is TaskClaim.Accepted)
        assertEquals(TaskClaim.Ignored, cold.claim(saved.id, saved.revision, token, true))
    }
    @Test fun collisionsRetryInBothOrdersAndDoNotLeaveColdStartSurprises() = runBlocking {
        for (trialFirst in listOf(false, true)) {
            val store = ScheduledTaskStore(Files.createTempDirectory("tasks-collision").toFile())
            val scheduler = Scheduler()
            var now = Instant.parse("2026-11-29T08:00:00Z").toEpochMilli()
            val runtime = ScheduledTasks(store, scheduler) { now }
            runtime.initialize(); runtime.save(task())
            val saved = store.read().tasks.single()
            val scheduled = scheduler.queued.last().second
            runtime.trial(saved.id)
            val trial = scheduler.queued.last().second
            now = saved.nextAt!!
            val first = if (trialFirst) trial else scheduled
            val second = if (trialFirst) scheduled else trial
            assertTrue(runtime.claim(saved.id, saved.revision, first, trialFirst) is TaskClaim.Accepted)
            assertEquals(TaskClaim.Retry, runtime.claim(saved.id, saved.revision, second, !trialFirst))
            // WorkManager retries this delivery, instead of treating it as successful and orphaning it.
            runtime.finish(saved.id, first, ScheduledOutcome(ScheduledStatus.COMPLETE))
            assertTrue(runtime.claim(saved.id, saved.revision, second, !trialFirst) is TaskClaim.Accepted)
            runtime.finish(saved.id, second, ScheduledOutcome(ScheduledStatus.COMPLETE))
            assertNull(store.read().tasks.single().pendingTrial)
            assertNull(store.read().tasks.single().activeToken)
            scheduler.queued.clear()
            val cold = ScheduledTasks(store, scheduler) { now }; cold.initialize()
            assertTrue(scheduler.queued.none { it.second == trial || it.second == scheduled })
            assertEquals(TaskClaim.Ignored, cold.claim(saved.id, saved.revision, trial, true))
            assertEquals(TaskClaim.Ignored, cold.claim(saved.id, saved.revision, scheduled, false))
        }
    }
    @Test fun interruptedOrUnsafeWinnerInvalidatesCollidingRetry() = runBlocking {
        for (coldStart in listOf(false, true)) {
            val store = ScheduledTaskStore(Files.createTempDirectory("tasks-collision-stop").toFile())
            val scheduler = Scheduler()
            var now = Instant.parse("2026-11-29T08:00:00Z").toEpochMilli()
            val runtime = ScheduledTasks(store, scheduler) { now }
            runtime.initialize(); runtime.save(task())
            val saved = store.read().tasks.single(); val token = scheduler.queued.last().second
            runtime.trial(saved.id); val trial = scheduler.queued.last().second; now = saved.nextAt!!
            assertTrue(runtime.claim(saved.id, saved.revision, token, false) is TaskClaim.Accepted)
            assertEquals(TaskClaim.Retry, runtime.claim(saved.id, saved.revision, trial, true))
            if (!coldStart) runtime.finish(saved.id, token, ScheduledOutcome(ScheduledStatus.ATTENTION))
            scheduler.queued.clear()
            val cold = ScheduledTasks(store, scheduler) { now }; cold.initialize()
            assertFalse(store.read().tasks.single().enabled)
            assertNull(store.read().tasks.single().pendingTrial)
            assertTrue(scheduler.queued.isEmpty())
            assertEquals(TaskClaim.Ignored, cold.claim(saved.id, saved.revision, trial, true))
        }
    }
    @Test fun serializerRoundTripIncludesBindingsAndResult() = runBlocking {
        val task = task().copy(personaId = "personas/reporter", summary = "你好", lastAt = 123, sessionId = "result")
        val bytes = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(TaskBook(listOf(task)), bytes)
        assertEquals(TaskBook(listOf(task)), TaskBookSerializer.readFrom(bytes.toByteArray().inputStream()))
    }

    @Test fun staleEditorPreservesLatestOutcomeAndAutomaticPause() = runBlocking {
        for (status in listOf(ScheduledStatus.COMPLETE, ScheduledStatus.ATTENTION, ScheduledStatus.FAILED,
            ScheduledStatus.INTERRUPTED, ScheduledStatus.SAFE_MODE)) {
            val store = ScheduledTaskStore(Files.createTempDirectory("tasks-edit-result").toFile())
            val scheduler = Scheduler()
            var now = Instant.parse("2026-11-29T08:59:00Z").toEpochMilli()
            val runtime = ScheduledTasks(store, scheduler) { now }
            runtime.initialize(); runtime.save(task())
            val editor = store.read().tasks.single()
            val token = scheduler.queued.last().second
            now = editor.nextAt!!
            assertTrue(runtime.claim(editor.id, editor.revision, token, false) is TaskClaim.Accepted)
            // Saving while execution is still active must remain rejected.
            assertTrue(runCatching { runtime.save(editor.copy(name = "Edited")) }.isFailure)
            runtime.bound(editor.id, token, "latest-result")
            val finished = runtime.finish(editor.id, token, ScheduledOutcome(status, "Latest summary"))!!
            scheduler.queued.clear()
            runtime.save(editor.copy(name = "Edited", prompt = "Updated prompt", model = ModelRef("p", "new"),
                personaId = "new-persona", schedule = editor.schedule.copy(time = "10:00")))
            val saved = store.read().tasks.single()
            assertEquals("Edited", saved.name); assertEquals("Updated prompt", saved.prompt)
            assertEquals(ModelRef("p", "new"), saved.model); assertEquals("new-persona", saved.personaId)
            assertEquals("10:00", saved.schedule.time); assertNotEquals(editor.revision, saved.revision)
            assertEquals(finished.status, saved.status); assertEquals(finished.enabled, saved.enabled)
            assertEquals(finished.sessionId, saved.sessionId); assertEquals(finished.summary, saved.summary)
            assertEquals(finished.lastAt, saved.lastAt); assertEquals(finished.lastToken, saved.lastToken)
            assertEquals(if (saved.enabled) 1 else 0, scheduler.queued.size)
            assertEquals(TaskClaim.Ignored, runtime.claim(editor.id, editor.revision, token, false))
            if (!saved.enabled) {
                assertNull(saved.nextAt)
                val cold = ScheduledTasks(store, scheduler) { now }; cold.initialize()
                assertTrue(scheduler.queued.isEmpty())
                assertEquals(saved, store.read().tasks.single())
                // Only an explicit enable operation may restore recurrence.
                cold.enable(saved.id, true)
                assertTrue(store.read().tasks.single().enabled)
                assertEquals(1, scheduler.queued.size)
            }
        }
    }

    @Test fun staleEditorPreservesConcurrentManualDisable() = runBlocking {
        val store = ScheduledTaskStore(Files.createTempDirectory("tasks-edit-disable").toFile())
        val scheduler = Scheduler()
        val runtime = ScheduledTasks(store, scheduler)
        runtime.initialize(); runtime.save(task())
        val editor = store.read().tasks.single()
        runtime.enable(editor.id, false)
        scheduler.queued.clear()
        runtime.save(editor.copy(name = "Edited"))
        assertEquals("Edited", store.read().tasks.single().name)
        assertFalse(store.read().tasks.single().enabled)
        assertTrue(scheduler.queued.isEmpty())
    }
}
