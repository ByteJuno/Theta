package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.provider.ModelRef
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
        val expedited = mutableListOf<String>()
        override suspend fun expedite(task: ScheduledTask, token: String) { expedited += token }
        val queued = mutableListOf<Pair<ScheduledTask, String>>()
        val cancelled = mutableListOf<String>()
        val withdrawn = mutableListOf<Pair<String, String>>()
        override suspend fun cancelTrial(id: String, token: String) { withdrawn += id to token }
        override suspend fun enqueue(task: ScheduledTask, token: String, at: Long, trial: Boolean) { queued += task to token }
        override suspend fun cancel(id: String) { cancelled += id }
    }
    private fun task() = ScheduledTask(name = "Daily", prompt = "Read headlines", model = ModelRef("provider", "model"),
        schedule = TaskSchedule(ScheduleKind.DAILY, "UTC", "09:00"))

    @Test fun taskChannelsAreOptInAndCanBeSwitchedBackWithoutChangingAnOldResult() = runBlocking {
        val root = Files.createTempDirectory("task-channel").toFile()
        val store = ScheduledTaskStore(root)
        val tasks = ScheduledTasks(store, Scheduler()) { 1777777777777L }
        val original = task().copy(sessionId = "old", enabled = false)
        tasks.save(original)
        assertFalse(store.read().tasks.single().channel)
        tasks.save(original.copy(channel = true))
        val updated = ScheduledTaskStore(root).read().tasks.single()
        assertTrue(updated.channel)
        tasks.save(updated.copy(channel = false))
        val restored = store.read().tasks.single()
        assertFalse(restored.channel)
        assertEquals("old", restored.sessionId)
    }

    @Test fun groupBindingReuseSessionRetentionAndUnchangedGuardrailsPersistAndEvaluateCleanly() = runBlocking {
        val root = Files.createTempDirectory("task-guardrails").toFile()
        val store = ScheduledTaskStore(root)
        val tasks = ScheduledTasks(store, Scheduler()) { 1777777777777L }
        val configured = task().copy(
            channel = true,
            groupId = "group-news",
            reuseSession = true,
            retentionLimit = 50,
            skipUnchangedArchive = false,
            delivery = TaskDelivery.IMPORTANT,
        )
        tasks.save(configured)
        val reloaded = ScheduledTaskStore(root).read().tasks.single()
        assertEquals("group-news", reloaded.groupId)
        assertTrue(reloaded.reuseSession)
        assertEquals(50, reloaded.retentionLimit)
        assertFalse(reloaded.skipUnchangedArchive)

        // Switching off reuseSession clears persistentSessionId; clearing deleted group resets groupId.
        tasks.clearGroupReferences("group-news")
        assertNull(store.read().tasks.single().groupId)

        // shouldDiscardUnchangedArchive honors delivery, trial, reuseSession, and skipUnchangedArchive guardrails.
        val watchdog = task().copy(
            status = ScheduledStatus.COMPLETE,
            delivery = TaskDelivery.IMPORTANT,
            summary = "Nothing new",
            skipUnchangedArchive = true,
        )
        assertTrue(watchdog.shouldDiscardUnchangedArchive(null, TaskReport(false, "Nothing new"), trial = false))
        assertFalse(watchdog.shouldDiscardUnchangedArchive(null, TaskReport(true, "Alert"), trial = false))
        assertFalse(watchdog.shouldDiscardUnchangedArchive(null, TaskReport(false, "Nothing new"), trial = true))
        assertFalse(watchdog.copy(reuseSession = true).shouldDiscardUnchangedArchive(null, TaskReport(false, "Nothing new"), trial = false))
        assertFalse(watchdog.copy(skipUnchangedArchive = false).shouldDiscardUnchangedArchive(null, TaskReport(false, "Nothing new"), trial = false))

        val changedWatcher = watchdog.copy(delivery = TaskDelivery.CHANGED)
        assertTrue(changedWatcher.shouldDiscardUnchangedArchive(ScheduledOutcome(ScheduledStatus.COMPLETE, "Nothing new"), null, trial = false))
        assertFalse(changedWatcher.shouldDiscardUnchangedArchive(ScheduledOutcome(ScheduledStatus.COMPLETE, "Old"), null, trial = false))
    }

    @Test fun withdrawingATrialKeepsItsRecurringAlarmAndDoesNotCancelAnotherTrial() = runBlocking {
        val scheduler = Scheduler()
        var clock = Instant.parse("2026-12-14T08:00:00Z").toEpochMilli()
        val store = ScheduledTaskStore(Files.createTempDirectory("withdraw-trial").toFile())
        val tasks = ScheduledTasks(store, scheduler) { clock }
        val daily = task()
        tasks.save(daily.copy(schedule = daily.schedule.copy(exactWakeup = true)))
        val (saved, token) = scheduler.queued.single()
        scheduler.cancelled.clear()
        tasks.trial(saved.id)
        val old = store.read().tasks.single()
        tasks.trial(saved.id)
        val current = store.read().tasks.single()
        assertFalse(tasks.stop(old))
        assertTrue(tasks.stop(current))
        assertFalse(tasks.stop(current))
        assertEquals(saved, store.read().tasks.single())
        assertEquals(listOf(saved.id to current.pendingTrial), scheduler.withdrawn)
        assertTrue(scheduler.cancelled.isEmpty())
        assertEquals(TaskClaim.Ignored, tasks.claim(saved.id, saved.revision, current.pendingTrial!!, true))
        clock = saved.nextAt!!
        tasks.wake(saved.id, token)
        assertEquals(listOf(token), scheduler.expedited)
        assertTrue(tasks.claim(saved.id, saved.revision, token, false, viaAlarm = true) is TaskClaim.Accepted)
        assertFalse(tasks.stop(current))
        assertTrue(tasks.admitted(saved.id, saved.revision, token))
    }

    @Test fun stoppingOnlyTheDisplayedOccurrencePausesRecurrenceAndKeepsItsSession() = runBlocking {
        val scheduler = Scheduler()
        var clock = Instant.parse("2026-12-14T08:00:00Z").toEpochMilli()
        val store = ScheduledTaskStore(Files.createTempDirectory("stop-scheduled").toFile())
        val tasks = ScheduledTasks(store, scheduler) { clock }
        tasks.save(task())
        val (saved, first) = scheduler.queued.single()
        clock = saved.nextAt!!
        val old = (tasks.claim(saved.id, saved.revision, first, false) as TaskClaim.Accepted).task
        tasks.finish(saved.id, first, ScheduledOutcome(ScheduledStatus.COMPLETE))
        val (second, token) = scheduler.queued.last()
        clock = second.nextAt!!
        val current = (tasks.claim(saved.id, second.revision, token, false) as TaskClaim.Accepted).task
        scheduler.cancelled.clear()
        assertFalse(tasks.stop(old))
        assertTrue(scheduler.cancelled.isEmpty())
        tasks.bound(saved.id, token, "second")
        assertTrue(tasks.stop(current))
        assertFalse(tasks.stop(current))
        assertEquals(listOf(saved.id), scheduler.cancelled)
        assertFalse(tasks.admitted(saved.id, second.revision, token))
        val stopped = requireNotNull(tasks.finish(saved.id, token, ScheduledOutcome(ScheduledStatus.INTERRUPTED)))
        assertFalse(stopped.enabled)
        assertNull(stopped.nextAt)
        assertEquals("second", stopped.runs.first().sessionId)
        assertEquals(ScheduledStatus.INTERRUPTED, stopped.status)
        assertEquals(TaskDispatch(clock, false), stopped.runs.first().dispatch)
        assertEquals(2, scheduler.queued.size)
        tasks.trial(saved.id)
        val queued = store.read().tasks.single()
        val trial = queued.pendingTrial!!
        val running = (tasks.claim(saved.id, queued.revision, trial, true) as TaskClaim.Accepted).task
        assertFalse(tasks.stop(queued))
        assertTrue(tasks.stop(running))
        assertFalse(tasks.admitted(saved.id, queued.revision, trial))
        val clean = requireNotNull(tasks.finish(saved.id, trial,
            ScheduledOutcome(ScheduledStatus.INTERRUPTED, cleanInterruption = true)))
        assertEquals(ScheduledStatus.STOPPED, clean.status)
        assertFalse(clean.stopRequested)
        assertFalse(clean.needsReview)
        assertFalse(clean.enabled)
        val data = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(store.read(), data)
        assertFalse(data.toString("UTF-8").contains("STOPPED"))
        assertEquals(clean, TaskBookSerializer.readFrom(data.toByteArray().inputStream()).tasks.single())
        tasks.trial(saved.id)
        val unexpected = store.read().tasks.single().pendingTrial!!
        assertTrue(tasks.claim(saved.id, clean.revision, unexpected, true) is TaskClaim.Accepted)
        val interrupted = tasks.finish(saved.id, unexpected, ScheduledOutcome(ScheduledStatus.INTERRUPTED, cleanInterruption = true))!!
        assertEquals(ScheduledStatus.INTERRUPTED, interrupted.status)
        assertTrue(interrupted.needsReview)
    }

    @Test fun switchingOffChecksOccurrenceAndRetainsProgressIfCompletionWins() = runBlocking {
        val scheduler = Scheduler()
        val store = ScheduledTaskStore(Files.createTempDirectory("switch-scheduled").toFile())
        var clock = Instant.parse("2026-12-19T08:00:00Z").toEpochMilli()
        val tasks = ScheduledTasks(store, scheduler) { clock }
        tasks.save(task().copy(notebook = TaskNotebook("note", true), delivery = TaskDelivery.IMPORTANT))
        val (saved, first) = scheduler.queued.single()
        clock = saved.nextAt!!
        val active = (tasks.claim(saved.id, saved.revision, first, false) as TaskClaim.Accepted).task
        assertFalse(tasks.enable(saved, false))
        assertTrue(tasks.admitted(saved.id, saved.revision, first))
        assertTrue(tasks.enable(active, false))
        assertFalse(tasks.admitted(saved.id, saved.revision, first))
        assertFalse(tasks.enable(active, false))
        val report = TaskReport(true, "new data")
        val finished = tasks.finish(saved.id, first, ScheduledOutcome(ScheduledStatus.COMPLETE, "answer", "page 2", report))!!
        assertEquals(ScheduledStatus.COMPLETE, finished.status)
        assertFalse(finished.enabled || finished.stopRequested)
        assertEquals("page 2", finished.notebook.result)
        assertEquals(report, finished.runs.single().report)
        assertNull(finished.nextAt)
        assertTrue(tasks.enable(finished, true))
        val (next, second) = scheduler.queued.last()
        clock = next.nextAt!!
        val running = (tasks.claim(next.id, next.revision, second, false) as TaskClaim.Accepted).task
        assertFalse(tasks.enable(active, false))
        assertTrue(tasks.enable(running, false))
        val stopped = tasks.finish(next.id, second, ScheduledOutcome(ScheduledStatus.INTERRUPTED, cleanInterruption = true))!!
        assertEquals(ScheduledStatus.STOPPED, stopped.status)
        assertEquals("page 2", stopped.notebook.result)
        assertFalse(TaskDelivery.REVIEW.shouldNotify(null, stopped))
        assertFalse(stopped.needsReview)
    }

    @Test fun exactWakeIsOptionalAndCompetesForTheSameDurableClaim() = runBlocking {
        val scheduler = Scheduler()
        var now = Instant.parse("2026-12-16T08:00:00Z").toEpochMilli()
        val store = ScheduledTaskStore(Files.createTempDirectory("exact-alarms").toFile())
        val tasks = ScheduledTasks(store, scheduler) { now }
        val daily = task()
        tasks.save(daily)
        tasks.refreshAlarms()
        assertEquals(1, scheduler.queued.size)
        val old = scheduler.queued.single().second
        tasks.save(daily.copy(schedule = daily.schedule.copy(exactWakeup = true)))
        val first = store.read().tasks.single()
        val token = scheduler.queued.last().second
        val encoded = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(store.read(), encoded)
        assertEquals(first, TaskBookSerializer.readFrom(encoded.toByteArray().inputStream()).tasks.single())
        tasks.refreshAlarms()
        assertEquals(3, scheduler.queued.size)
        tasks.wake(first.id, token)
        assertEquals(4, scheduler.queued.size)
        assertTrue(scheduler.expedited.isEmpty())
        now = first.nextAt!!
        tasks.wake(first.id, old)
        assertTrue(scheduler.expedited.isEmpty())
        tasks.wake(first.id, token)
        assertEquals(listOf(token), scheduler.expedited)
        val start = CompletableDeferred<Unit>()
        val attempts = listOf(scheduler.queued.last().second, scheduler.expedited.single()).mapIndexed { index, delivered ->
            async(Dispatchers.Default) {
                start.await()
                tasks.claim(first.id, first.revision, delivered, false, viaAlarm = index == 1)
            }
        }
        start.complete(Unit)
        val claims = attempts.awaitAll()
        assertEquals(1, claims.count { it is TaskClaim.Accepted })
        assertEquals(1, claims.count { it == TaskClaim.Ignored })
        tasks.wake(first.id, token)
        assertEquals(1, scheduler.expedited.size)
        tasks.finish(first.id, token, ScheduledOutcome(ScheduledStatus.COMPLETE))
        assertEquals(TaskClaim.Ignored, tasks.claim(first.id, first.revision, token, false))
        assertNull(tasks.finish(first.id, token, ScheduledOutcome(ScheduledStatus.FAILED)))
        val next = store.read().tasks.single()
        assertEquals(ScheduledStatus.COMPLETE, next.status)
        assertEquals(TaskDispatch(now, claims.last() is TaskClaim.Accepted), next.runs.single().dispatch)
        assertNull(next.activeDispatch)
        assertTrue(next.nextAt!! > now)
        val newToken = scheduler.queued.last().second
        assertTrue(tasks.enable(next, false))
        now = next.nextAt!!
        tasks.wake(first.id, newToken)
        assertEquals(1, scheduler.expedited.size)
    }

    @Test fun notebookRetainsTheMostRecentScheduledSuccessAcrossTrialsFailuresAndEdits() = runBlocking {
        val scheduler = Scheduler()
        var now = Instant.parse("2026-12-16T08:00:00Z").toEpochMilli()
        val store = ScheduledTaskStore(Files.createTempDirectory("task-notebook").toFile())
        val tasks = ScheduledTasks(store, scheduler) { now }
        tasks.save(task())
        val first = store.read().tasks.single()
        val notebook = TaskNotebook("Keep the release number", true)
        assertTrue(tasks.saveNotebook(first, notebook))
        assertFalse(tasks.saveNotebook(first, TaskNotebook("stale")))
        assertEquals(first.copy(notebook = notebook), store.read().tasks.single())
        assertEquals(1, scheduler.queued.size)
        val token = scheduler.queued.single().second
        now = first.nextAt!!
        val claim = tasks.claim(first.id, first.revision, token, false) as TaskClaim.Accepted
        assertEquals(notebook, claim.task.notebook)
        assertFalse(tasks.saveNotebook(claim.task, TaskNotebook()))
        now += 4400
        val done = tasks.finish(first.id, token, ScheduledOutcome(ScheduledStatus.COMPLETE, "Release notes", "Version 13"))!!
        assertEquals("Release notes", done.summary)
        assertEquals(notebook.copy(result = "Version 13", updatedAt = now), done.notebook)
        assertFalse(tasks.saveNotebook(first.copy(notebook = notebook), TaskNotebook()))
        tasks.save(first.copy(name = "new label"))
        val edited = store.read().tasks.single()
        assertEquals(done.notebook, edited.notebook)
        tasks.trial(first.id)
        val trial = scheduler.queued.last().second
        val test = tasks.claim(first.id, edited.revision, trial, true) as TaskClaim.Accepted
        assertTrue(test.task.notebook.appendTo("").contains("Version 13"))
        assertEquals(done.notebook, tasks.finish(first.id, trial, ScheduledOutcome(ScheduledStatus.COMPLETE, "trial"))!!.notebook)
        now = edited.nextAt!!
        val next = scheduler.queued.last().second
        val actual = tasks.claim(first.id, edited.revision, next, false) as TaskClaim.Accepted
        assertEquals(done.notebook, actual.task.notebook)
        val failed = tasks.finish(first.id, next, ScheduledOutcome(ScheduledStatus.FAILED, "unavailable"))!!
        assertEquals(done.notebook, failed.notebook)
        assertEquals(failed, listOf(failed, task()).directory(TaskScope.ALL, "release 13").single())
        val cleared = failed.notebook.edited(failed.notebook.note, carry = false, clear = false)
        assertTrue(tasks.saveNotebook(failed, cleared))
        val saved = store.read().tasks.single()
        assertEquals(failed.copy(notebook = TaskNotebook(notebook.note)), saved)
        tasks.delete(first.id)
        assertFalse(tasks.saveNotebook(saved, notebook))
        assertTrue(store.read().tasks.isEmpty())
    }

    @Test fun importantDeliveryRespectsFirstResultErrorsAndTaskScope() {
        val previous = ScheduledOutcome(ScheduledStatus.COMPLETE, "chapter 1")
        val current = task().copy(status = ScheduledStatus.COMPLETE, delivery = TaskDelivery.IMPORTANT,
            notebook = TaskNotebook(carryResult = true), summary = "still chapter 1")
        val stable = TaskReport(false, "nothing new")
        val delivery = current.delivery
        assertTrue(delivery.shouldNotify(null, current, stable))
        assertFalse(delivery.shouldNotify(previous, current, stable))
        assertTrue(delivery.shouldNotify(previous, current))
        assertTrue(delivery.shouldNotify(previous, current.copy(summary = "chapter 1"), stable.copy(changed = true)))
        val error = current.copy(status = ScheduledStatus.FAILED)
        assertTrue(delivery.shouldNotify(ScheduledOutcome(ScheduledStatus.FAILED), error, stable))
        assertTrue(current.runTools("trial-x").isEmpty())
        val token = current.revision + ":10"
        assertEquals(setOf(TASK_PROGRESS_KEY, TASK_REPORT_KEY), current.runTools(token))
        assertEquals(setOf(TASK_REPORT_KEY), current.copy(notebook = TaskNotebook()).runTools(token))
        assertEquals(setOf(TASK_PROGRESS_KEY), current.copy(delivery = TaskDelivery.SILENT).runTools(token))
    }

    @Test fun damagedProgressPausesOnlyItsTaskUntilTheNoteIsReviewed() = runBlocking {
        val others = task().copy(nextAt = 3000L)
        val affected = task().copy(nextAt = 5000L, pendingTrial = "trial-42",
            notebook = TaskNotebook("preserve", true).withResult("last chapter", 4200))
        val out = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(TaskBook(listOf(others, affected)), out)
        val damaged = out.toString("UTF-8").replace("\"resultTime\":4200", "\"resultTime\":{}")
        val dir = Files.createTempDirectory("task-isolation").toFile()
        dir.resolve("scheduled-tasks.json").writeText(damaged)
        val store = ScheduledTaskStore(dir)
        val scheduler = Scheduler()
        val runtime = ScheduledTasks(store, scheduler) { 0L }
        runtime.initialize()
        val paused = store.read().tasks.last()
        assertEquals(others, scheduler.queued.single().first)
        assertTrue(paused.notebookNeedsReview && paused.needsReview)
        assertFalse(paused.inProgress || paused.enabled)
        assertEquals("preserve", paused.notebook.note)
        assertTrue(runCatching { runtime.trial(paused.id) }.isFailure)
        assertTrue(runCatching { runtime.enable(paused, true) }.isFailure)
        assertTrue(runtime.saveNotebook(paused, paused.notebook))
        assertTrue(runtime.enable(store.read().tasks.last(), true))
        assertEquals(2, scheduler.queued.size)
        assertFalse(store.read().tasks.last().notebookNeedsReview)
    }

    @Test fun automaticProgressFitsWithoutOverwritingOtherNotesAtTheSizeLimit() = runBlocking {
        val running = task().copy(activeToken = "run", status = ScheduledStatus.RUNNING, lastAt = 123,
            nextAt = 5000L, notebook = TaskNotebook("manual", true).withResult("old", 110))
        val rows = List(62) { task().copy(prompt = "p".repeat(30000), notebook = TaskNotebook("manual")) } + running
        val extra = List(5) { task() }
        val bytes = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(TaskBook(rows + extra), bytes)
        val padding = (2_000_000 - bytes.size() - 2900) / extra.size
        val book = TaskBook(extra.map { it.copy(prompt = "x".repeat(it.prompt.length + padding)) } + rows)
        val completed = running.copy(activeToken = null, status = ScheduledStatus.COMPLETE, summary = "a".repeat(2000),
            notebook = running.notebook.withResult("a".repeat(2000), 1000)).recordResult(1000)
        val result = TaskBookSerializer.fitCompletion(book, completed)
        val out = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(result, out)
        assertEquals(book.tasks.dropLast(1), result.tasks.dropLast(1))
        assertEquals(completed.copy(notebook = running.notebook), result.tasks.last())
        assertEquals(result, TaskBookSerializer.readFrom(out.toByteArray().inputStream()))
    }

    @Test fun notebookIsOptionalAndBoundedAndQuotesUntrustedContents() = runBlocking {
        val original = task()
        assertEquals("existing", original.notebook.appendTo("existing"))
        val note = TaskNotebook("line\n\"quoted\"", true).withResult("x".repeat(1999) + "🌎", 42)
        assertEquals(1999, note.result.length)
        assertTrue(note.appendTo("existing").startsWith("existing\n\n"))
        assertTrue(note.appendTo("").contains("line\\n\\\"quoted\\\""))
        assertEquals(note, note.withResult(" ", 99))
        assertEquals(TaskNotebook(), TaskNotebook().withResult("disabled", 42))
        assertThrows(IllegalArgumentException::class.java) { TaskNotebook("n".repeat(2001)) }
        val history = task().copy(notebook = note, delivery = TaskDelivery.IMPORTANT, lastAt = 41L, lastToken = "scheduled",
            status = ScheduledStatus.COMPLETE).recordResult(42L, TaskReport(false, "Already read"))
        val pair = TaskBook(listOf(original, history))
        val out = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(pair, out)
        assertEquals(pair, TaskBookSerializer.readFrom(out.toByteArray().inputStream()))
    }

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
        assertEquals(TaskClaim.Retry, runtime.claim(saved.id, saved.revision, token, false))
        now = saved.nextAt!!
        assertEquals(TaskClaim.Ignored, runtime.claim(saved.id, saved.revision, token, false, viaAlarm = true))
        assertTrue(runtime.claim(saved.id, saved.revision, token, false) is TaskClaim.Accepted)
        assertEquals(TaskClaim.Ignored, runtime.claim(saved.id, saved.revision, token, false))
        runtime.finish(saved.id, token, ScheduledOutcome(ScheduledStatus.COMPLETE, "Read"))
        assertTrue(runtime.enable(store.read().tasks.single(), false))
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
    @Test fun dispatchSurvivesAColdRestartAndMalformedTimingDoesNotLoseAResult() = runBlocking {
        val store = ScheduledTaskStore(Files.createTempDirectory("task-alarm-recovery").toFile())
        val scheduler = Scheduler()
        var clock = Instant.parse("2026-12-14T08:00:00Z").toEpochMilli()
        val runtime = ScheduledTasks(store, scheduler) { clock }
        runtime.initialize()
        val daily = task()
        runtime.save(daily.copy(schedule = daily.schedule.copy(exactWakeup = true)))
        val (saved, token) = scheduler.queued.last()
        val planned = requireNotNull(saved.nextAt)
        clock = planned + 4300
        assertTrue(runtime.claim(saved.id, saved.revision, token, false, viaAlarm = true) is TaskClaim.Accepted)
        val encoded = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(store.read(), encoded)
        val reboot = TaskBookSerializer.readFrom(encoded.toByteArray().inputStream())
        val dispatch = TaskDispatch(planned, true)
        assertEquals(dispatch, reboot.tasks.single().activeDispatch)
        ScheduledTasks(store, scheduler) { clock }.initialize()
        val interrupted = store.read().tasks.single()
        assertNull(interrupted.activeDispatch)
        assertEquals(dispatch, interrupted.runs.single().dispatch)
        assertEquals(ScheduledStatus.INTERRUPTED, interrupted.runs.single().status)
        encoded.reset()
        TaskBookSerializer.writeTo(store.read(), encoded)
        assertEquals(interrupted, TaskBookSerializer.readFrom(encoded.toByteArray().inputStream()).tasks.single())
        val badTime = encoded.toString("UTF-8").replace("\"plannedAt\":$planned", "\"plannedAt\":{}")
        val recovered = TaskBookSerializer.readFrom(badTime.byteInputStream()).tasks.single()
        assertEquals(interrupted.copy(runs = listOf(interrupted.runs.single().copy(dispatch = null))), recovered)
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
        assertEquals(ScheduledStatus.INTERRUPTED, recovered.runs.single().status)
        assertNull(recovered.runs.single().finishedAt)
        assertEquals("session", recovered.runs.single().sessionId)
        assertFalse(recovered.enabled)
        assertEquals(TaskClaim.Ignored, cold.claim(task.id, task.revision, token, true))
        assertTrue(cold.enable(recovered, true)); cold.trial(task.id)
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
                assertTrue(cold.enable(saved, true))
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
        assertTrue(runtime.enable(editor, false))
        scheduler.queued.clear()
        runtime.save(editor.copy(name = "Edited"))
        assertEquals("Edited", store.read().tasks.single().name)
        assertFalse(store.read().tasks.single().enabled)
        assertTrue(scheduler.queued.isEmpty())
    }

    @Test fun toolSelectionIsExplicitAndCannotExpandWhenAnEntryIsDamaged() = runBlocking {
        suspend fun encode(scope: TaskToolScope): String {
            val out = java.io.ByteArrayOutputStream()
            TaskBookSerializer.writeTo(TaskBook(listOf(task().copy(toolScope = scope))), out)
            return out.toString("UTF-8")
        }
        suspend fun decode(text: String) = TaskBookSerializer.readFrom(text.byteInputStream()).tasks.single().toolScope
        assertNull(decode(encode(TaskToolScope())).groups)
        assertEquals(TaskToolScope.NO_TOOLS, decode(encode(TaskToolScope.NO_TOOLS)))
        val web = encode(TaskToolScope.WEB_ONLY)
        assertEquals(TaskToolScope.WEB_ONLY, decode(web))
        assertEquals(TaskToolScope.NO_TOOLS, decode(web.replace("WEB", "FUTURE")))
        assertEquals(TaskToolScope.NO_TOOLS, decode(web.replace("[\"WEB\"]", "false")))
        val selection = TaskToolScope(setOf(TaskToolGroup.WEB, TaskToolGroup.MEMORY_READ))
        assertEquals(selection, decode(encode(selection)))
        assertTrue(selection.includeMemory)
    }

    @Test fun scheduledModelChoiceAndRequestDetailsSurviveAnEditOrProcessLoss() = runBlocking {
        val store = ScheduledTaskStore(Files.createTempDirectory("task-route").toFile())
        val scheduler = Scheduler()
        val tasks = ScheduledTasks(store, scheduler) { 1000L }
        val original = task().copy(followDefault = true, reasoning = "medium", toolScope = TaskToolScope.WEB_ONLY)
        tasks.save(original)
        tasks.trial(original.id)
        val (trial, token) = scheduler.queued.last()
        val current = (tasks.claim(trial.id, trial.revision, token, true) as TaskClaim.Accepted).task
        assertNull(current.modelChoice.model)
        assertEquals("medium", current.modelChoice.effort)
        val requested = TaskRunModel("River", "actual", "low")
        tasks.bound(trial.id, token, "s1", requested)
        suspend fun roundTrip(): ScheduledTask {
            val data = java.io.ByteArrayOutputStream()
            TaskBookSerializer.writeTo(store.read(), data)
            val bytes = data.toString("UTF-8")
            assertFalse(bytes.contains("NO_MODEL"))
            return TaskBookSerializer.readFrom(bytes.byteInputStream()).tasks.single()
        }
        assertEquals(requested, roundTrip().activeModel)
        val cold = ScheduledTasks(store, scheduler) { 2000L }
        cold.initialize()
        val stopped = roundTrip()
        assertEquals(ScheduledStatus.INTERRUPTED, stopped.status)
        assertNull(stopped.activeModel)
        assertEquals(requested, stopped.runs.single().requested)
        assertEquals("actual", stopped.runs.single().modelId)
        assertEquals(stopped, listOf(stopped).directory(TaskScope.ALL, "river actual").single())
        cold.save(stopped.copy(followDefault = false, reasoning = null, model = ModelRef("new", "pin"),
            toolScope = TaskToolScope.NO_TOOLS))
        val pinned = roundTrip()
        assertEquals(TaskToolScope.NO_TOOLS, pinned.toolScope)
        assertEquals(TaskToolScope.WEB_ONLY, pinned.runs.single().toolScope)
        assertNull(pinned.reasoning)
        assertEquals("pin", pinned.modelChoice.model?.modelId)
        assertEquals(requested, pinned.runs.single().requested)
        cold.trial(trial.id)
        val (_, second) = scheduler.queued.last()
        assertTrue(cold.claim(trial.id, pinned.revision, second, true) is TaskClaim.Accepted)
        cold.finish(trial.id, second, ScheduledOutcome(ScheduledStatus.NO_MODEL))
        val missing = roundTrip()
        assertEquals(ScheduledStatus.NO_MODEL, missing.status)
        assertTrue(missing.needsReview)
        assertFalse(missing.enabled)
        assertNull(missing.runs.first().requested)
        assertEquals(requested, missing.runs.last().requested)
    }

    @Test fun historyTracksOccurrenceNotStaleEditorOrDuplicateDeliveries() = runBlocking {
        val store = ScheduledTaskStore(Files.createTempDirectory("task-timeline").toFile())
        val scheduler = Scheduler()
        var clock = 1000L
        val runtime = ScheduledTasks(store, scheduler) { clock }
        runtime.initialize()
        runtime.save(task().copy(status = ScheduledStatus.COMPLETE, lastAt = 800, summary = "legacy", sessionId = "old"))
        val original = store.read().tasks.single()
        clock = original.nextAt!!
        val token = scheduler.queued.last().second
        assertTrue(runtime.claim(original.id, original.revision, token, false) is TaskClaim.Accepted)
        runtime.bound(original.id, token, "first")
        clock += 4100
        runtime.finish(original.id, token, ScheduledOutcome(ScheduledStatus.COMPLETE, "news"))
        assertNull(runtime.finish(original.id, token, ScheduledOutcome(ScheduledStatus.FAILED)))
        runtime.save(original.copy(model = ModelRef("local", "updated"), delivery = TaskDelivery.CHANGED))
        runtime.trial(original.id)
        val (trial, trialToken) = scheduler.queued.last()
        val claim = runtime.claim(trial.id, trial.revision, trialToken, true) as TaskClaim.Accepted
        assertEquals(ScheduledOutcome(ScheduledStatus.COMPLETE, "news"), claim.previous)
        assertEquals(TaskDelivery.CHANGED, claim.task.delivery)
        runtime.bound(trial.id, trialToken, "second")
        runtime.finish(trial.id, trialToken, ScheduledOutcome(ScheduledStatus.ATTENTION, "review"))
        val final = store.read()
        val runs = final.tasks.single().runs
        assertEquals(listOf("second", "first", "old"), runs.map { it.sessionId })
        assertEquals(listOf(true, false, null), runs.map { it.trial })
        assertEquals(listOf("updated", "model", null), runs.map { it.modelId })
        assertEquals(4100L, runs[1].finishedAt!! - runs[1].startedAt)
        val output = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(final, output)
        assertEquals(final, TaskBookSerializer.readFrom(output.toByteArray().inputStream()))
        val damaged = output.toString("UTF-8").replaceFirst("\"start\":", "\"broken\":")
        val recovered = TaskBookSerializer.readFrom(damaged.byteInputStream()).tasks.single()
        assertEquals(final.tasks.single().copy(runs = runs.drop(1)), recovered)
    }

    @Test fun oldRunsAreTrimmedBeforeTheyCrowdOutScheduleDefinitions() = runBlocking {
        var row = task().copy(status = ScheduledStatus.COMPLETE, summary = "结".repeat(179) + "🌏")
        repeat(53) { row = row.copy(lastAt = it.toLong()).recordResult(it.toLong()) }
        assertEquals(50, row.runs.size)
        assertEquals(3L, row.runs.last().startedAt)
        assertEquals(179, row.runs.first().preview.length)
        val store = ScheduledTaskStore(Files.createTempDirectory("task-timeline-limit").toFile())
        val fitted = store.update { TaskBook(List(100) { task().copy(runs = row.runs) }) }
        assertEquals(100, fitted.tasks.size)
        assertTrue(fitted.tasks.all { it.runs.size in 1..49 && it.runs.first().startedAt == 52L })
        val output = java.io.ByteArrayOutputStream()
        TaskBookSerializer.writeTo(fitted, output)
        assertEquals(fitted, TaskBookSerializer.readFrom(output.toByteArray().inputStream()))
    }

    @Test fun deliveryUsesSavedSummaryBeyondThePreviewAndDoesNotHideStatusChanges() {
        val same = task().copy(status = ScheduledStatus.COMPLETE, summary = "A".repeat(200) + " green")
        val previous = ScheduledOutcome(same.status, same.summary)
        assertTrue(TaskDelivery.ALWAYS.shouldNotify(previous, same))
        assertTrue(TaskDelivery.CHANGED.shouldNotify(null, same))
        assertFalse(TaskDelivery.CHANGED.shouldNotify(previous, same.copy(summary = same.summary + " ")))
        assertTrue(TaskDelivery.CHANGED.shouldNotify(previous, same.copy(summary = same.summary + "!")))
        assertTrue(TaskDelivery.CHANGED.shouldNotify(previous, same.copy(status = ScheduledStatus.FAILED)))
        assertFalse(TaskDelivery.REVIEW.shouldNotify(previous, same))
        assertTrue(TaskDelivery.REVIEW.shouldNotify(previous, same.copy(status = ScheduledStatus.INTERRUPTED)))
        assertFalse(TaskDelivery.SILENT.shouldNotify(null, same.copy(status = ScheduledStatus.ATTENTION)))
    }

    @Test fun lateOccurrenceAdvancesOnlyOnceWithoutAdmittingAModelOrLosingPendingTrial() = runBlocking {
        for (duringQuietHours in listOf(false, true)) {
            val store = ScheduledTaskStore(Files.createTempDirectory("task-late").toFile())
            val scheduler = Scheduler()
            var clock = Instant.parse("2026-12-14T08:00:00Z").toEpochMilli()
            val runtime = ScheduledTasks(store, scheduler) { clock }
            val quiet = QuietHours(java.time.LocalTime.of(23, 0), java.time.LocalTime.of(7, 30))
            val old = task().copy(schedule = TaskSchedule(ScheduleKind.DAILY, "UTC", "09:00", quiet = quiet, catchUpMinutes = 5),
                status = ScheduledStatus.COMPLETE, lastAt = 800, summary = "old", sessionId = "old-session")
            runtime.initialize()
            runtime.save(old)
            val (saved, scheduled) = scheduler.queued.last()
            runtime.trial(saved.id)
            val trial = scheduler.queued.last().second
            clock = if (duringQuietHours) Instant.parse("2026-12-14T23:30:00Z").toEpochMilli() else saved.nextAt!! + 300001L
            assertEquals(TaskClaim.Ignored, runtime.claim(saved.id, saved.revision, scheduled, false))
            assertEquals(TaskClaim.Ignored, runtime.claim(saved.id, saved.revision, scheduled, false))
            val skipped = store.read().tasks.single()
            assertEquals(if (duringQuietHours) ScheduledStatus.QUIET else ScheduledStatus.MISSED, skipped.status)
            assertNull(skipped.sessionId)
            assertNull(skipped.activeToken)
            assertEquals(TaskDispatch(saved.nextAt!!, false), skipped.runs.first().dispatch)
            assertNull(skipped.runs.last().dispatch)
            assertEquals(listOf(null, "old-session"), skipped.runs.map { it.sessionId })
            assertEquals(Instant.parse("2026-12-15T09:00:00Z").toEpochMilli(), skipped.nextAt)
            assertEquals(3, scheduler.queued.size)
            assertTrue(runtime.claim(saved.id, saved.revision, trial, true) is TaskClaim.Accepted)
            runtime.finish(saved.id, trial, ScheduledOutcome(ScheduledStatus.COMPLETE))
            assertNull(store.read().tasks.single().runs.first().dispatch)
            assertEquals(skipped.nextAt, store.read().tasks.single().nextAt)
        }
    }

    @Test fun lateOneTimeScheduleDoesNotResurrectOnColdStart() = runBlocking {
        val store = ScheduledTaskStore(Files.createTempDirectory("task-missed").toFile())
        val scheduler = Scheduler()
        var clock = Instant.parse("2026-12-14T08:00:00Z").toEpochMilli()
        val runtime = ScheduledTasks(store, scheduler) { clock }
        runtime.initialize()
        runtime.save(task().copy(schedule = TaskSchedule(ScheduleKind.ONCE, "UTC", "09:00", "2026-12-14", catchUpMinutes = 0)))
        val (saved, token) = scheduler.queued.single()
        clock = saved.nextAt!! + 120001L
        assertEquals(TaskClaim.Ignored, runtime.claim(saved.id, saved.revision, token, false))
        val skipped = store.read().tasks.single()
        assertFalse(skipped.enabled)
        assertNull(skipped.nextAt)
        assertEquals(ScheduledStatus.MISSED, skipped.runs.single().status)
        ScheduledTasks(store, scheduler) { clock }.initialize()
        assertEquals(1, scheduler.queued.size)
    }
}
