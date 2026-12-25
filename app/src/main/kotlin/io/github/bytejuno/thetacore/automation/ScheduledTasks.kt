package io.github.bytejuno.thetacore.automation

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface TaskScheduler {
    suspend fun enqueue(task: ScheduledTask, token: String, at: Long, trial: Boolean = false)
    suspend fun expedite(task: ScheduledTask, token: String) = Unit
    suspend fun cancelTrial(id: String, token: String)
    suspend fun cancel(id: String)
}

internal sealed interface TaskClaim {
    data class Accepted(val task: ScheduledTask, val previous: ScheduledOutcome?) : TaskClaim
    data object Retry : TaskClaim
    data object Ignored : TaskClaim
}

/** Definitions are authoritative; WorkManager input only identifies an occurrence.
 * Durable claim precedes model IO. A stopped/uncertain occurrence is never replayed. */
internal class ScheduledTasks(
    val store: ScheduledTaskStore,
    private val scheduler: TaskScheduler,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val gate = Mutex()
    private var initialized = false
    suspend fun initialize() = gate.withLock {
        if (initialized) return@withLock
        val book = store.update { b -> b.copy(tasks = b.tasks.map {
            if (it.activeToken == null) it else it.copy(enabled = false, nextAt = null, activeToken = null,
                pendingTrial = null, stopRequested = false, status = ScheduledStatus.INTERRUPTED).recordResult(finishedAt = null)
        }) }
        book.tasks.forEach {
            if (it.enabled) schedule(it) else if (it.pendingTrial == null) scheduler.cancel(it.id)
            it.pendingTrial?.let { token -> scheduler.enqueue(it, token, now(), trial = true) }
        }
        initialized = true
    }
    /** Permission and reboot broadcasts restore future alarms without reviving interrupted runs. */
    suspend fun refreshAlarms() = gate.withLock {
        val current = now()
        store.read().tasks.filter { it.enabled && it.schedule.exactWakeup && (it.nextAt ?: 0) > current }
            .forEach { schedule(it) }
    }

    suspend fun wake(id: String, token: String) = gate.withLock {
        val task = store.read().tasks.singleOrNull { it.id == id } ?: return@withLock
        val at = task.nextAt ?: return@withLock
        if (!task.enabled || !task.schedule.exactWakeup || token != "${task.revision}:$at" || token == task.lastToken) return@withLock
        if (at > now()) schedule(task) else scheduler.expedite(task, token)
    }

    suspend fun save(task: ScheduledTask) = gate.withLock {
        val existing = store.read().tasks.firstOrNull { it.id == task.id }
        check(existing?.activeToken == null)
        // Completion or disabling may win the gate after the editor captured its snapshot.
        // Only definition fields belong to the editor; retain the current outcome and pause.
        val edited = existing?.copy(name = task.name, prompt = task.prompt, schedule = task.schedule,
            model = task.model, followDefault = task.followDefault, reasoning = task.reasoning,
            personaId = task.personaId, delivery = task.delivery, toolScope = task.toolScope, channel = task.channel,
            groupId = task.groupId, reuseSession = task.reuseSession, retentionLimit = task.retentionLimit,
            skipUnchangedArchive = task.skipUnchangedArchive,
            persistentSessionId = if (task.reuseSession) existing.persistentSessionId else null) ?: task
        val next = edited.schedule.next(Instant.ofEpochMilli(now()))?.toEpochMilli()
        require(!edited.enabled || next != null)
        val saved = edited.copy(revision = UUID.randomUUID().toString(), nextAt = next.takeIf { edited.enabled },
            activeToken = null, pendingTrial = null)
        store.update { it.copy(tasks = it.tasks.filterNot { old -> old.id == saved.id } + saved) }
        scheduler.cancel(saved.id)
        if (saved.enabled) schedule(saved)
    }
    suspend fun saveNotebook(expected: ScheduledTask, value: TaskNotebook): Boolean = gate.withLock {
        // Keep the scheduled occurrence and any pending work intact. A stale edit must never
        // overwrite a completed result, a different task definition or a deleted task.
        var saved = false
        store.update { book ->
            val current = book.tasks.firstOrNull { it.id == expected.id } ?: return@update book
            if (current.inProgress || current.revision != expected.revision || current.notebook != expected.notebook ||
                current.notebookNeedsReview != expected.notebookNeedsReview) return@update book
            saved = true
            book.copy(tasks = book.tasks.map {
                if (it.id == current.id) it.copy(notebook = value, notebookNeedsReview = false) else it
            })
        }
        saved
    }
    private suspend fun current(expected: ScheduledTask): ScheduledTask? = store.read().tasks.singleOrNull {
        it.id == expected.id && it.revision == expected.revision && it.activeToken == expected.activeToken &&
            it.pendingTrial == expected.pendingTrial && it.lastToken == expected.lastToken && !it.stopRequested
    }

    suspend fun enable(expected: ScheduledTask, enabled: Boolean): Boolean = gate.withLock {
        val old = current(expected) ?: return@withLock false
        check(!enabled || !old.inProgress && !old.notebookNeedsReview)
        if (!enabled && old.activeToken != null) {
            pauseRunning(old)
            return@withLock true
        }
        val next = if (enabled) old.schedule.next(Instant.ofEpochMilli(now()))?.toEpochMilli() else null
        require(!enabled || next != null)
        val saved = old.copy(enabled = enabled, nextAt = next, pendingTrial = null, revision = UUID.randomUUID().toString())
        withContext(NonCancellable) {
            store.update { b -> b.copy(tasks = b.tasks.map { if (it.id == old.id) saved else it }) }
            scheduler.cancel(old.id)
            if (enabled) schedule(saved)
        }
        true
    }

    private suspend fun pauseRunning(task: ScheduledTask) = withContext(NonCancellable) {
        // Keep the admitted revision until finalization. A successful result may be committing
        // its notebook and report while the user taps Stop. stopRequested blocks new admission.
        val saved = task.copy(enabled = false, nextAt = null, pendingTrial = null, stopRequested = true)
        store.update { book -> book.copy(tasks = book.tasks.map { if (it.id == task.id) saved else it }) }
        scheduler.cancel(task.id)
    }
    /** A queued trial can be withdrawn without disturbing the normal request or its alarm.
     * A running worker may have performed external actions, so keep recurrence paused until reviewed. */
    suspend fun stop(expected: ScheduledTask): Boolean = gate.withLock {
        val task = current(expected) ?: return@withLock false
        if (task.activeToken != null) pauseRunning(task) else {
            val pending = task.pendingTrial ?: return@withLock false
            withContext(NonCancellable) {
                store.update { book -> book.copy(tasks = book.tasks.map {
                    if (it.id == task.id) task.copy(pendingTrial = null) else it
                }) }
                scheduler.cancelTrial(task.id, pending)
            }
        }
        true
    }

    suspend fun delete(id: String) = gate.withLock {
        store.update { b -> b.copy(tasks = b.tasks.filterNot { it.id == id }) }
        scheduler.cancel(id)
    }
    suspend fun trial(id: String) = gate.withLock {
        val task = requireNotNull(store.read().tasks.firstOrNull { it.id == id })
        check(task.activeToken == null && !task.notebookNeedsReview)
        val token = "trial-${UUID.randomUUID()}"
        val saved = task.copy(pendingTrial = token)
        store.update { b -> b.copy(tasks = b.tasks.map { if (it.id == id) saved else it }) }
        scheduler.enqueue(saved, token, now(), trial = true)
    }
    private suspend fun schedule(task: ScheduledTask) {
        task.nextAt?.let { scheduler.enqueue(task, "${task.revision}:$it", it) }
    }
    suspend fun claim(id: String, revision: String, token: String, trial: Boolean, viaAlarm: Boolean = false): TaskClaim = gate.withLock {
        val task = store.read().tasks.firstOrNull { it.id == id } ?: return@withLock TaskClaim.Ignored
        if (task.revision != revision || task.lastToken == token) return@withLock TaskClaim.Ignored
        if (trial && task.pendingTrial != token) return@withLock TaskClaim.Ignored
        if (viaAlarm && (trial || !task.schedule.exactWakeup)) return@withLock TaskClaim.Ignored
        val started = now()
        val dispatch = if (trial) null else {
            val planned = task.nextAt ?: return@withLock TaskClaim.Ignored
            if (!task.enabled || token != "${task.revision}:$planned") return@withLock TaskClaim.Ignored
            // Wall clock adjustments can make an elapsed-time WorkManager request arrive early.
            if (planned > started) return@withLock TaskClaim.Retry
            TaskDispatch(planned, viaAlarm)
        }
        // A valid occurrence colliding with another claim remains owned by WorkManager.
        // Result.retry keeps it live now, rather than reviving a stranded request on cold start.
        if (task.activeToken != null) return@withLock TaskClaim.Retry
        val next = if (trial) task.nextAt else task.schedule.next(Instant.ofEpochMilli(started))?.toEpochMilli()
        val skip = if (trial) null else task.schedule.skipReason(requireNotNull(task.nextAt), started)
        if (skip != null) {
            val skipped = task.copy(runs = task.completedRuns(), status = skip, lastAt = started, lastToken = token,
                enabled = next != null, nextAt = next, activeDispatch = dispatch, sessionId = null, summary = "").recordResult(null)
            store.update { b -> b.copy(tasks = b.tasks.map { if (it.id == id) skipped else it }) }
            if (skipped.enabled) schedule(skipped)
            return@withLock TaskClaim.Ignored
        }
        val claimed = task.copy(runs = task.completedRuns(), activeToken = token, lastToken = token, lastAt = started, status = ScheduledStatus.RUNNING,
            summary = "", sessionId = null, nextAt = next, activeDispatch = dispatch,
            pendingTrial = task.pendingTrial.takeUnless { trial }, enabled = task.enabled && (trial || next != null))
        store.update { b -> b.copy(tasks = b.tasks.map { if (it.id == id) claimed else it }) }
        TaskClaim.Accepted(claimed, task.lastAt?.let { ScheduledOutcome(task.status, task.summary) })
    }
    suspend fun bound(id: String, token: String, session: String, model: TaskRunModel? = null) = gate.withLock {
        val task = requireNotNull(store.read().tasks.firstOrNull { it.id == id && it.activeToken == token })
        store.update { b -> b.copy(tasks = b.tasks.map {
            if (it.id == id) task.copy(
                sessionId = session,
                activeModel = model,
                persistentSessionId = if (task.reuseSession) session else task.persistentSessionId,
            ) else it
        }) }
    }

    /** Clears the session pointer after an unchanged watchdog session is discarded, retaining the lightweight TaskRun audit row. */
    suspend fun clearDiscardedRunSession(id: String, sessionId: String) = gate.withLock {
        store.update { book ->
            book.copy(tasks = book.tasks.map { task ->
                if (task.id != id) task else task.copy(
                    sessionId = task.sessionId.takeUnless { it == sessionId },
                    runs = task.runs.map { run -> if (run.sessionId == sessionId) run.copy(sessionId = null) else run },
                )
            })
        }
    }

    /** Clears deleted group references on any scheduled tasks bound to [groupId]. */
    suspend fun clearGroupReferences(groupId: String) = gate.withLock {
        store.update { book ->
            if (book.tasks.none { it.groupId == groupId }) book
            else book.copy(tasks = book.tasks.map { task ->
                if (task.groupId == groupId) task.copy(groupId = null) else task
            })
        }
    }
    suspend fun admitted(id: String, revision: String, token: String): Boolean = gate.withLock {
        store.read().tasks.any { it.id == id && it.revision == revision && it.activeToken == token && !it.stopRequested }
    }
    suspend fun finish(id: String, token: String, outcome: ScheduledOutcome): ScheduledTask? = gate.withLock {
        val task = store.read().tasks.firstOrNull { it.id == id && it.activeToken == token } ?: return@withLock null
        val status = if (task.stopRequested && outcome.status == ScheduledStatus.INTERRUPTED && outcome.cleanInterruption)
            ScheduledStatus.STOPPED else outcome.status
        val stop = status.needsReview || status == ScheduledStatus.STOPPED
        val finished = now()
        val summary = outcome.summary.take(2000).dropLastWhile { it.isHighSurrogate() }
        val tools = if (outcome.status == ScheduledStatus.COMPLETE) task.runTools(token) else emptySet()
        val notebook = if (TASK_PROGRESS_KEY in tools) task.notebook.withResult(outcome.progress ?: summary, finished) else task.notebook
        val report = outcome.report?.takeIf { TASK_REPORT_KEY in tools }
        val saved = store.complete(task.copy(activeToken = null, stopRequested = false, status = status, summary = summary, notebook = notebook,
            enabled = task.enabled && !stop, nextAt = task.nextAt.takeUnless { stop }, pendingTrial = task.pendingTrial.takeUnless { stop })
            .recordResult(finished, report))
        if (saved.enabled) schedule(saved)
        // No self-cancellation: stale requests reject themselves against the durable definition.
        saved
    }
}
