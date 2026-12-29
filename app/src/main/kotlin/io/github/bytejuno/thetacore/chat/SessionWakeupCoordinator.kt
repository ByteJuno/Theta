package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.terminal.TerminalSessionExitEvent
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates reactive session wakeups across local background processes and durable session timers.
 * Never holds [gate] across [wakeSession] or [presence] calls to prevent lock-order deadlocks.
 */
internal class SessionWakeupCoordinator(
    private val store: SessionWakeupStore,
    private val scheduler: SessionWakeupScheduler,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val autoWakeCap: Int = DEFAULT_SESSION_AUTO_WAKE_CAP,
    private val pollIntervalMs: (Int) -> Long = { it * 1_000L },
    private val observeProcessExit: ((String, (TerminalSessionExitEvent) -> Unit) -> Unit)? = null,
    private val unobserveProcessExit: ((String) -> Unit)? = null,
    private val isProcessRunning: ((String) -> Boolean)? = null,
    private val readProcessTail: ((String) -> String?)? = null,
    private val runToolProbe: (suspend (sessionId: String, toolKey: String, argsJson: String) -> WatchProbeResult)? = null,
    private val runHttpProbe: (suspend (url: String) -> WatchProbeResult)? = null,
    private val presence: ChatTaskPresence = ChatTaskPresence.None,
    private val stopDelegation: (String) -> Unit = {},
    private val wakeBlockReason: ((String) -> Int?)? = null,
    private val wakeSession: suspend (String, SessionWakeupEvent) -> WakeDeliveryResult,
) {
    private val gate = Mutex()
    private var loadedFromStore = false
    private var initialized = false
    private var book = SessionWakeupBook()
    private val mutableTimeline = MutableStateFlow<Map<String, List<TaskCheckpoint>>>(emptyMap())
    val timeline = mutableTimeline.asStateFlow()
    private val continuing = mutableMapOf<String, TaskCheckpoint>()
    private val draining = mutableSetOf<String>()
    private val blockedEvents = mutableSetOf<String>()
    private val blockedReasons = mutableMapOf<String, Int>()
    private val deferredIdle = mutableSetOf<String>()
    private val limitReached = mutableSetOf<String>()
    private val watchJobs = mutableMapOf<String, Job>()
    private val watchTelemetry = mutableMapOf<String, WatchLiveTelemetry>()
    @Volatile private var pendingEventSessions: Set<String> = emptySet()
    private val mutableWatchesBySession = MutableStateFlow<Map<String, List<SessionWakeupSummary>>>(emptyMap())
    val watchesBySession: StateFlow<Map<String, List<SessionWakeupSummary>>> = mutableWatchesBySession.asStateFlow()
    // A durable deadline is not proof that the in-process batch is still alive after restart.
    private val mutableDelegations = MutableStateFlow<Map<String, String>>(emptyMap())
    val liveDelegations = mutableDelegations.asStateFlow()

    suspend fun runWithDelegationPresence(session: String, run: suspend () -> Unit) {
        val token = delegationPresenceId()
        mutableDelegations.update { it + (token to session) }
        try {
            try {
                presence.update(token, ChatTaskProgress.BackgroundWait(""), ChatTaskRunMeta(session))
            } catch (_: Exception) {
                // A service admission timeout is not a batch cancellation. Check the actual job below.
            }
            currentCoroutineContext().ensureActive()
            run()
        } finally {
            mutableDelegations.update { it - token }
            withContext(NonCancellable) { runCatching { presence.finish(token, null) } }
        }
    }
    private val mutableLimitReached = MutableStateFlow<Set<String>>(emptySet())
    val autoWakeLimitReached: StateFlow<Set<String>> = mutableLimitReached.asStateFlow()

    suspend fun initialize() {
        val overdueTimers = mutableListOf<String>()
        val futureTimers = mutableListOf<SessionWakeupWatch>()
        val sessionsToDrain = mutableSetOf<String>()
        val lostPresenceIds = mutableListOf<String>()
        val activePresence = mutableSetOf<String>()
        val watchesToStart = mutableListOf<SessionWakeupWatch>()
        val toReobserve = mutableListOf<String>()
        val toCancel = mutableListOf<String>()

        gate.withLock {
            if (initialized) return
            val loaded = if (loadedFromStore) book else store.read().also { loadedFromStore = true }
            book = loaded
            // A completed dispatch is not permission to repeat commands after a process loss.
            loaded.trail.groupBy { it.session to it.watch }.values.forEach { entries ->
                val last = entries.last()
                if (last.phase == WakeupTaskPhase.CONTINUING) mark(last.session, last.watch, last.label, WakeupTaskPhase.INTERRUPTED)
            }
            val currentTime = now()
            val survivingWatches = mutableListOf<SessionWakeupWatch>()
            val newEvents = loaded.pendingEvents.toMutableList()
            val lostNotifiedTerminals = mutableSetOf<String>()

            for (watch in loaded.watches) {
                when (watch.kind) {
                    SessionWakeupKind.PROCESS_EXIT, SessionWakeupKind.PROCESS_HEARTBEAT -> {
                        val tid = watch.terminalSessionId
                        if (tid == null || isProcessRunning?.invoke(tid) != true) {
                            toCancel += watch.id
                            if (tid != null) lostPresenceIds += tid
                            if (watch.kind == SessionWakeupKind.PROCESS_EXIT && tid != null && lostNotifiedTerminals.add(tid)) {
                                newEvents += SessionWakeupEvent(
                                    id = UUID.randomUUID().toString(),
                                    sessionId = watch.sessionId,
                                    watchId = watch.id,
                                    kind = SessionWakeupKind.PROCESS_EXIT,
                                    label = watch.label,
                                    prompt = watch.prompt,
                                    createdAtMs = currentTime,
                                    processLostAfterRestart = true,
                                    terminalSessionId = tid,
                                    originCallId = watch.originCallId,
                                )
                                sessionsToDrain += watch.sessionId
                            }
                        } else {
                            survivingWatches += watch
                            activePresence += processPresenceId(tid)
                            if (watch.kind == SessionWakeupKind.PROCESS_EXIT) {
                                toReobserve += tid
                            } else {
                                val triggerAt = watch.triggerAtMs ?: currentTime
                                if (triggerAt <= currentTime) overdueTimers += watch.id
                                else futureTimers += watch
                            }
                        }
                    }
                    SessionWakeupKind.TIMER -> {
                        survivingWatches += watch
                        val triggerAt = watch.triggerAtMs ?: currentTime
                        if (triggerAt <= currentTime) overdueTimers += watch.id
                        else futureTimers += watch
                    }
                    SessionWakeupKind.CONDITION_WATCH -> {
                        val spec = watch.watchSpec
                        if (spec == null || spec.expiresAtMs <= currentTime) {
                            toCancel += watch.id
                            newEvents += SessionWakeupEvent(
                                id = UUID.randomUUID().toString(),
                                sessionId = watch.sessionId,
                                watchId = watch.id,
                                kind = SessionWakeupKind.CONDITION_WATCH,
                                label = watch.label,
                                prompt = watch.prompt,
                                createdAtMs = currentTime,
                                triggerReason = "Watch expired while the app was inactive",
                                timedOut = true,
                                originCallId = watch.originCallId,
                            )
                            sessionsToDrain += watch.sessionId
                        } else {
                            survivingWatches += watch
                            futureTimers += watch
                            activePresence += watchPresenceId(watch.id)
                            watchesToStart += watch
                        }
                    }
                }
            }
            newEvents.forEach { sessionsToDrain += it.sessionId }
            loaded.autoWakeCounts.filterValues { it >= autoWakeCap }.keys.forEach { limitReached += it }
            book = book.copy(watches = survivingWatches, pendingEvents = newEvents)
            newEvents.filterNot { it in loaded.pendingEvents }.forEach { event -> recordReady(event) }
            persistAndPublishLocked()
            initialized = true
        }

        toCancel.forEach { runCatching { scheduler.cancel(it) } }
        lostPresenceIds.distinct().forEach { syncMonitor(processPresenceId(it)) }
        toReobserve.distinct().forEach { tid ->
            observeProcessExit?.invoke(tid) { exit -> scope.launch { onProcessExited(exit) } }
        }
        activePresence.forEach { syncMonitor(it) }
        futureTimers.forEach { runCatching { scheduler.schedule(it) } }
        watchesToStart.forEach { launchConditionWatchLoop(it) }
        overdueTimers.forEach { onTimerFired(it) }
        sessionsToDrain.forEach { drainSession(it) }
    }

    suspend fun refreshSchedules() {
        ensureInitialized()
        val timers = gate.withLock {
            book.watches.filter { it.triggerAtMs != null && it.triggerAtMs > now() }
        }
        timers.forEach { runCatching { scheduler.schedule(it) } }
    }

    suspend fun registerProcessWatch(
        sessionId: String,
        terminalSessionId: String,
        label: String?,
        notifyOnExit: Boolean,
        notifyAfterSeconds: Int?,
        wakeupPrompt: String?,
        originCallId: String? = null,
    ): String? {
        ensureInitialized()
        if (!notifyOnExit && notifyAfterSeconds == null) return null
        require(notifyAfterSeconds == null || notifyAfterSeconds in MIN_SESSION_WAKEUP_DELAY_SECONDS..MAX_SESSION_WAKEUP_DELAY_SECONDS) {
            "notifyAfterSeconds must be within $MIN_SESSION_WAKEUP_DELAY_SECONDS..$MAX_SESSION_WAKEUP_DELAY_SECONDS"
        }
        val cleanLabel = sanitizeWakeupLabel(label, terminalSessionId)
        val cleanPrompt = wakeupPrompt.orEmpty().trim().take(2_000)
        val cleanOriginCallId = originCallId?.trim()?.takeIf { it.isNotEmpty() }
        val currentTime = now()
        var exitWatch: SessionWakeupWatch? = null
        var heartbeatWatch: SessionWakeupWatch? = null

        gate.withLock {
            val needed = (if (notifyOnExit) 1 else 0) + (if (notifyAfterSeconds != null) 1 else 0)
            val existingCount = book.watches.count { it.sessionId == sessionId }
            require(existingCount + needed <= MAX_WAKEUPS_PER_SESSION) {
                "Too many pending wakeups for this session (limit $MAX_WAKEUPS_PER_SESSION)"
            }
            val added = mutableListOf<SessionWakeupWatch>()
            if (notifyOnExit) {
                exitWatch = SessionWakeupWatch(
                    id = "wake-" + UUID.randomUUID().toString().take(8),
                    sessionId = sessionId,
                    kind = SessionWakeupKind.PROCESS_EXIT,
                    label = cleanLabel,
                    prompt = cleanPrompt,
                    createdAtMs = currentTime,
                    terminalSessionId = terminalSessionId,
                    cancelCondition = WakeupCancelCondition.NEVER,
                    originCallId = cleanOriginCallId,
                )
                added += exitWatch!!
            }
            if (notifyAfterSeconds != null) {
                heartbeatWatch = SessionWakeupWatch(
                    id = "wake-" + UUID.randomUUID().toString().take(8),
                    sessionId = sessionId,
                    kind = SessionWakeupKind.PROCESS_HEARTBEAT,
                    label = cleanLabel,
                    prompt = cleanPrompt,
                    createdAtMs = currentTime,
                    triggerAtMs = currentTime + notifyAfterSeconds * 1_000L,
                    remainingIterations = 1,
                    terminalSessionId = terminalSessionId,
                    cancelCondition = WakeupCancelCondition.ANY_EVENT,
                    originCallId = cleanOriginCallId,
                )
                added += heartbeatWatch!!
            }
            added.forEach { mark(it.sessionId, it.id, it.label, WakeupTaskPhase.WAITING) }
            book = book.copy(watches = book.watches + added)
            persistAndPublishLocked()
        }

        heartbeatWatch?.let { runCatching { scheduler.schedule(it) } }
        syncMonitor(processPresenceId(terminalSessionId))
        if (exitWatch != null) {
            observeProcessExit?.invoke(terminalSessionId) { exit ->
                scope.launch { onProcessExited(exit) }
            }
        }
        return buildList {
            if (exitWatch != null) add("Exit wakeup registered (${exitWatch!!.id}).")
            if (heartbeatWatch != null) add("Heartbeat wakeup set in ${notifyAfterSeconds}s (${heartbeatWatch!!.id}).")
        }.joinToString(" ")
    }

    suspend fun registerTimerWatch(
        sessionId: String,
        delaySeconds: Int,
        prompt: String,
        label: String? = null,
        intervalSeconds: Int? = null,
        maxIterations: Int? = null,
        cancelCondition: WakeupCancelCondition = WakeupCancelCondition.ANY_EVENT,
        exactWakeup: Boolean = true,
        originCallId: String? = null,
    ): SessionWakeupWatch {
        ensureInitialized()
        require(delaySeconds in MIN_SESSION_WAKEUP_DELAY_SECONDS..MAX_SESSION_WAKEUP_DELAY_SECONDS) {
            "delaySeconds must be within $MIN_SESSION_WAKEUP_DELAY_SECONDS..$MAX_SESSION_WAKEUP_DELAY_SECONDS"
        }
        require(intervalSeconds == null || intervalSeconds in MIN_SESSION_WAKEUP_DELAY_SECONDS..MAX_SESSION_WAKEUP_DELAY_SECONDS) {
            "intervalSeconds must be within $MIN_SESSION_WAKEUP_DELAY_SECONDS..$MAX_SESSION_WAKEUP_DELAY_SECONDS"
        }
        val iterations = maxIterations ?: if (intervalSeconds != null) DEFAULT_MAX_WAKEUP_ITERATIONS else 1
        require(iterations in 1..MAX_WAKEUP_ITERATIONS) {
            "maxIterations must be within 1..$MAX_WAKEUP_ITERATIONS"
        }
        val trimmedPrompt = prompt.trim()
        require(trimmedPrompt.isNotEmpty() && trimmedPrompt.length <= 2_000) {
            "prompt must be non-empty and at most 2000 characters"
        }
        val currentTime = now()
        val watch = SessionWakeupWatch(
            id = "wake-" + UUID.randomUUID().toString().take(8),
            sessionId = sessionId,
            kind = SessionWakeupKind.TIMER,
            label = sanitizeWakeupLabel(label, trimmedPrompt),
            prompt = trimmedPrompt,
            createdAtMs = currentTime,
            triggerAtMs = currentTime + delaySeconds * 1_000L,
            intervalSeconds = intervalSeconds,
            remainingIterations = iterations,
            cancelCondition = cancelCondition,
            exactWakeup = exactWakeup,
            originCallId = originCallId?.trim()?.takeIf { it.isNotEmpty() },
        )
        gate.withLock {
            val existingCount = book.watches.count { it.sessionId == sessionId }
            require(existingCount < MAX_WAKEUPS_PER_SESSION) {
                "Too many pending wakeups for this session (limit $MAX_WAKEUPS_PER_SESSION)"
            }
            mark(watch.sessionId, watch.id, watch.label, WakeupTaskPhase.WAITING)
            book = book.copy(watches = book.watches + watch)
            persistAndPublishLocked()
        }
        runCatching { scheduler.schedule(watch) }
        return watch
    }

    suspend fun registerConditionWatch(
        sessionId: String,
        label: String?,
        prompt: String,
        intervalSeconds: Int,
        spec: SessionWatchSpec,
        cancelCondition: WakeupCancelCondition = WakeupCancelCondition.ANY_EVENT,
        originCallId: String? = null,
    ): SessionWakeupWatch {
        ensureInitialized()
        require(intervalSeconds in MIN_WATCH_INTERVAL_SECONDS..MAX_WATCH_INTERVAL_SECONDS) {
            "intervalSeconds must be within $MIN_WATCH_INTERVAL_SECONDS..$MAX_WATCH_INTERVAL_SECONDS"
        }
        val trimmedPrompt = prompt.trim()
        require(trimmedPrompt.isNotEmpty() && trimmedPrompt.length <= 2_000) {
            "prompt must be non-empty and at most 2000 characters"
        }
        spec.matchRegex?.takeIf { it.isNotBlank() }?.let { compileWatchRegex(it, spec.ignoreCase) }
        spec.alsoWakeOnRegex?.takeIf { it.isNotBlank() }?.let { compileWatchRegex(it, spec.ignoreCase) }
        val currentTime = now()
        val watch = SessionWakeupWatch(
            id = "wake-" + UUID.randomUUID().toString().take(8),
            sessionId = sessionId,
            kind = SessionWakeupKind.CONDITION_WATCH,
            label = sanitizeWakeupLabel(label, trimmedPrompt),
            prompt = trimmedPrompt,
            createdAtMs = currentTime,
            triggerAtMs = spec.expiresAtMs,
            intervalSeconds = intervalSeconds,
            remainingIterations = 1,
            cancelCondition = cancelCondition,
            exactWakeup = false,
            watchSpec = spec,
            originCallId = originCallId?.trim()?.takeIf { it.isNotEmpty() },
        )
        gate.withLock {
            val existingCount = book.watches.count { it.sessionId == sessionId }
            require(existingCount < MAX_WAKEUPS_PER_SESSION) {
                "Too many pending wakeups for this session (limit $MAX_WAKEUPS_PER_SESSION)"
            }
            mark(watch.sessionId, watch.id, watch.label, WakeupTaskPhase.WAITING)
            book = book.copy(watches = book.watches + watch)
            watchTelemetry[watch.id] = WatchLiveTelemetry(lastCheckedAtMs = currentTime, checkCount = 0)
            persistAndPublishLocked()
        }
        runCatching { scheduler.schedule(watch) }
        syncMonitor(watchPresenceId(watch.id))
        launchConditionWatchLoop(watch)
        return watch
    }

    suspend fun listWatches(sessionId: String): List<SessionWakeupWatch> {
        ensureInitialized()
        return gate.withLock { book.watches.filter { it.sessionId == sessionId } }
    }

    suspend fun onProcessExited(exit: TerminalSessionExitEvent) {
        ensureInitialized()
        val affectedSessions = mutableSetOf<String>()
        val cancelIds = mutableListOf<String>()
        val shouldDrain = mutableSetOf<String>()
        val droppedJobs = mutableListOf<Job>()
        val changedMonitors = mutableSetOf<String>()

        gate.withLock {
            val matching = book.watches.filter { it.terminalSessionId == exit.sessionId }
            if (matching.isEmpty()) return
            val primaryBySession = matching.groupBy { it.sessionId }
            val removeIds = matching.mapTo(mutableSetOf()) { it.id }
            cancelIds += matching.filter { it.triggerAtMs != null }.map { it.id }
            val newEvents = book.pendingEvents.toMutableList()

            for ((sessionId, watches) in primaryBySession) {
                affectedSessions += sessionId
                if (exit.stoppedExplicitly) {
                    newEvents.removeAll { it.sessionId == sessionId && it.terminalSessionId == exit.sessionId }
                    continue
                }
                val fallback = book.watches.filter {
                    it.sessionId == sessionId && it.id !in removeIds && it.cancelCondition == WakeupCancelCondition.ANY_EVENT
                }
                removeIds += fallback.map { it.id }
                cancelIds += fallback.filter { it.triggerAtMs != null }.map { it.id }
                fallback.forEach { dropped ->
                    watchJobs.remove(dropped.id)?.let(droppedJobs::add)
                    watchTelemetry.remove(dropped.id)
                    dropped.monitorId()?.let { changedMonitors += it }
                }
                val primary = watches.firstOrNull { it.kind == SessionWakeupKind.PROCESS_EXIT } ?: continue
                newEvents += SessionWakeupEvent(
                    id = UUID.randomUUID().toString(),
                    sessionId = sessionId,
                    watchId = primary.id,
                    kind = SessionWakeupKind.PROCESS_EXIT,
                    label = primary.label,
                    prompt = primary.prompt,
                    createdAtMs = now(),
                    exitCode = exit.exitCode,
                    durationMs = exit.durationMs,
                    outputTail = exit.outputTail,
                    terminalSessionId = exit.sessionId,
                    originCallId = primary.originCallId,
                )
                shouldDrain += sessionId
            }

            book = book.copy(
                watches = book.watches.filterNot { it.id in removeIds },
                pendingEvents = newEvents,
            )
            persistAndPublishLocked()
        }

        droppedJobs.forEach { it.cancel() }
        unobserveProcessExit?.invoke(exit.sessionId)
        changedMonitors += processPresenceId(exit.sessionId)
        changedMonitors.forEach { syncMonitor(it) }
        cancelIds.distinct().forEach { runCatching { scheduler.cancel(it) } }
        shouldDrain.forEach { drainSession(it) }
    }

    suspend fun onTimerFired(watchId: String) {
        ensureInitialized()
        var reschedule: SessionWakeupWatch? = null
        var drainTarget: String? = null
        val cancelIds = mutableListOf<String>()
        val droppedJobs = mutableListOf<Job>()
        val changedMonitors = mutableSetOf<String>()

        gate.withLock {
            val watch = book.watches.firstOrNull { it.id == watchId } ?: return
            val currentTime = now()
            when (watch.kind) {
                SessionWakeupKind.PROCESS_HEARTBEAT -> {
                    val remainingWatches = book.watches.filterNot { it.id == watch.id }
                    val tid = watch.terminalSessionId
                    watch.monitorId()?.let { changedMonitors += it }
                    if (tid == null || isProcessRunning?.invoke(tid) != true) {
                        book = book.copy(watches = remainingWatches)
                        persistAndPublishLocked()
                        return@withLock
                    }
                    val tail = readProcessTail?.invoke(tid)
                    val event = SessionWakeupEvent(
                        id = UUID.randomUUID().toString(),
                        sessionId = watch.sessionId,
                        watchId = watch.id,
                        kind = SessionWakeupKind.PROCESS_HEARTBEAT,
                        label = watch.label,
                        prompt = watch.prompt,
                        createdAtMs = currentTime,
                        outputTail = tail,
                        terminalSessionId = tid,
                        originCallId = watch.originCallId,
                    )
                    book = book.copy(
                        watches = remainingWatches,
                        pendingEvents = book.pendingEvents + event,
                    )
                    drainTarget = watch.sessionId
                    persistAndPublishLocked()
                }
                SessionWakeupKind.TIMER -> {
                    val nextRemaining = (watch.remainingIterations - 1).coerceAtLeast(0)
                    val interval = watch.intervalSeconds
                    val updatedWatches = if (nextRemaining > 0 && interval != null) {
                        val next = watch.copy(
                            triggerAtMs = currentTime + interval * 1_000L,
                            remainingIterations = nextRemaining,
                        )
                        reschedule = next
                        book.watches.map { if (it.id == watch.id) next else it }
                    } else {
                        book.watches.filterNot { it.id == watch.id }
                    }
                    val event = SessionWakeupEvent(
                        id = UUID.randomUUID().toString(),
                        sessionId = watch.sessionId,
                        watchId = watch.id,
                        kind = SessionWakeupKind.TIMER,
                        label = watch.label,
                        prompt = watch.prompt,
                        createdAtMs = currentTime,
                        iterationRemaining = nextRemaining,
                        originCallId = watch.originCallId,
                    )
                    val toDrop = if (watch.cancelCondition == WakeupCancelCondition.ANY_EVENT) {
                        updatedWatches.filter {
                            it.sessionId == watch.sessionId && it.id != watch.id &&
                                it.cancelCondition == WakeupCancelCondition.ANY_EVENT
                        }
                    } else emptyList()
                    cancelIds += toDrop.filter { it.triggerAtMs != null }.map { it.id }
                    toDrop.forEach { dropped ->
                        watchJobs.remove(dropped.id)?.let(droppedJobs::add)
                        watchTelemetry.remove(dropped.id)
                        dropped.monitorId()?.let { changedMonitors += it }
                    }
                    val dropIds = toDrop.mapTo(mutableSetOf()) { it.id }
                    book = book.copy(
                        watches = updatedWatches.filterNot { it.id in dropIds },
                        pendingEvents = book.pendingEvents + event,
                    )
                    drainTarget = watch.sessionId
                    persistAndPublishLocked()
                }
                SessionWakeupKind.CONDITION_WATCH -> {
                    val expiresAt = watch.watchSpec?.expiresAtMs ?: 0L
                    if (currentTime < expiresAt) return
                    val checks = watchTelemetry[watch.id]?.checkCount ?: 0
                    val (_, jobs) = completeConditionWatchLocked(watch, timedOut = true, reason = "Backup timeout reached", outputTail = null, checkCount = checks)
                    droppedJobs += jobs
                    drainTarget = watch.sessionId
                    cancelIds += watch.id
                    changedMonitors += watchPresenceId(watch.id)
                }
                SessionWakeupKind.PROCESS_EXIT -> return
            }
        }

        droppedJobs.forEach { it.cancel() }
        cancelIds.distinct().forEach { id -> runCatching { scheduler.cancel(id) } }
        changedMonitors.forEach { syncMonitor(it) }
        reschedule?.let { runCatching { scheduler.schedule(it) } }
        drainTarget?.let { drainSession(it) }
    }

    suspend fun triggerNow(sessionId: String, watchId: String) {
        ensureInitialized()
        if (gate.withLock { book.pendingEvents.any { it.sessionId == sessionId && it.id == watchId } }) {
            drainSession(sessionId)
            return
        }
        val (watch, prevChecks, oldJob) = gate.withLock {
            val match = book.watches.firstOrNull { it.sessionId == sessionId && it.id == watchId } ?: return
            val existingJob = if (match.kind == SessionWakeupKind.CONDITION_WATCH) watchJobs.remove(watchId) else null
            Triple(match, watchTelemetry[watchId]?.checkCount ?: 0, existingJob)
        }
        oldJob?.cancel()
        if (watch.kind == SessionWakeupKind.CONDITION_WATCH) {
            val probe = executeProbe(watch)
            completeConditionWatch(
                watchId = watchId,
                timedOut = false,
                reason = "Manual check requested",
                outputTail = probe.outputText,
                checkCount = prevChecks + 1,
            )
        } else if (watch.kind == SessionWakeupKind.PROCESS_EXIT) {
            val tid = watch.terminalSessionId ?: return
            val tail = readProcessTail?.invoke(tid)
            gate.withLock {
                val event = SessionWakeupEvent(
                    id = UUID.randomUUID().toString(),
                    sessionId = sessionId,
                    watchId = watch.id,
                    kind = SessionWakeupKind.PROCESS_HEARTBEAT,
                    label = watch.label,
                    prompt = watch.prompt,
                    createdAtMs = now(),
                    outputTail = tail,
                    terminalSessionId = tid,
                    originCallId = watch.originCallId,
                )
                book = book.copy(pendingEvents = book.pendingEvents + event)
                persistAndPublishLocked()
            }
            drainSession(sessionId)
        } else {
            runCatching { scheduler.cancel(watchId) }
            onTimerFired(watchId)
        }
    }

    suspend fun cancelWatch(sessionId: String, watchId: String): Boolean {
        ensureInitialized()
        val removed = gate.withLock {
            if (book.pendingEvents.any { it.sessionId == sessionId && it.id == watchId }) {
                if (sessionId in draining) return false
                val cancelled = book.pendingEvents.first { it.sessionId == sessionId && it.id == watchId }
                mark(sessionId, cancelled.watchId, cancelled.label, WakeupTaskPhase.CANCELLED)
                book = book.copy(pendingEvents = book.pendingEvents.filterNot { it.sessionId == sessionId && it.id == watchId })
                persistAndPublishLocked()
                return true
            }
            val match = book.watches.firstOrNull { it.sessionId == sessionId && it.id == watchId } ?: return false
            mark(sessionId, watchId, match.label, WakeupTaskPhase.CANCELLED)
            book = book.copy(watches = book.watches.filterNot { it.id == watchId })
            persistAndPublishLocked()
            match
        }
        cleanupRemovedWatches(listOf(removed))
        return true
    }

    suspend fun cancelTerminalWatches(sessionId: String, terminalSessionId: String? = null): Int {
        ensureInitialized()
        val (removedWatches, removedCount) = gate.withLock {
            val matches = book.watches.filter {
                it.sessionId == sessionId &&
                    if (terminalSessionId != null) it.terminalSessionId == terminalSessionId else it.terminalSessionId != null
            }
            val pendingMatches = if (sessionId in draining) emptyList() else book.pendingEvents.filter {
                it.sessionId == sessionId &&
                    if (terminalSessionId != null) it.terminalSessionId == terminalSessionId else it.terminalSessionId != null
            }
            if (matches.isEmpty() && pendingMatches.isEmpty()) return 0
            val watchIds = matches.mapTo(mutableSetOf()) { it.id }
            val pendingIds = pendingMatches.mapTo(mutableSetOf()) { it.id }
            matches.forEach { mark(sessionId, it.id, it.label, WakeupTaskPhase.CANCELLED) }
            pendingMatches.forEach { mark(sessionId, it.watchId, it.label, WakeupTaskPhase.CANCELLED) }
            blockedEvents.removeAll(pendingIds)
            pendingIds.forEach { blockedReasons.remove(it) }
            book = book.copy(
                watches = book.watches.filterNot { it.id in watchIds },
                pendingEvents = book.pendingEvents.filterNot { it.id in pendingIds },
            )
            persistAndPublishLocked()
            matches to (matches.size + pendingMatches.size)
        }
        if (removedWatches.isNotEmpty()) cleanupRemovedWatches(removedWatches)
        return removedCount
    }

    suspend fun cancelAllForSession(sessionId: String): Int {
        val removed = gate.withLock {
            ensureLoadedLocked()
            val matches = book.watches.filter { it.sessionId == sessionId }
            matches.forEach { mark(sessionId, it.id, it.label, WakeupTaskPhase.CANCELLED) }
            book.pendingEvents.filter { it.sessionId == sessionId }.forEach {
                mark(sessionId, it.watchId, it.label, WakeupTaskPhase.CANCELLED)
            }
            book = book.copy(
                watches = book.watches.filterNot { it.sessionId == sessionId },
                pendingEvents = book.pendingEvents.filterNot { it.sessionId == sessionId },
            )
            persistAndPublishLocked()
            matches
        }
        cleanupRemovedWatches(removed)
        return removed.size
    }

    suspend fun onUserMessageSent(sessionId: String) {
        val removed = gate.withLock {
            ensureLoadedLocked()
            val toRemove = book.watches.filter {
                it.sessionId == sessionId && it.cancelCondition != WakeupCancelCondition.NEVER
            }
            val removeIds = toRemove.mapTo(mutableSetOf()) { it.id }
            val hadCount = book.autoWakeCounts.containsKey(sessionId)
            val hadLimit = limitReached.remove(sessionId)
            if (toRemove.isEmpty() && !hadCount && !hadLimit) return
            book = book.copy(
                watches = book.watches.filterNot { it.id in removeIds },
                autoWakeCounts = book.autoWakeCounts - sessionId,
            )
            persistAndPublishLocked()
            toRemove
        }
        cleanupRemovedWatches(removed)
    }

    suspend fun onSessionStoppedByUser(sessionId: String) {
        stopDelegation(sessionId)
        cancelAllForSession(sessionId)
    }

    suspend fun onSessionDeleted(sessionId: String) {
        stopDelegation(sessionId)
        val removed = gate.withLock {
            ensureLoadedLocked()
            val matches = book.watches.filter { it.sessionId == sessionId }
            limitReached.remove(sessionId)
            continuing.remove(sessionId)
            book = book.copy(
                trail = book.trail.filterNot { it.session == sessionId },
                watches = book.watches.filterNot { it.sessionId == sessionId },
                pendingEvents = book.pendingEvents.filterNot { it.sessionId == sessionId },
                autoWakeCounts = book.autoWakeCounts - sessionId,
            )
            persistAndPublishLocked()
            matches
        }
        cleanupRemovedWatches(removed)
    }

    fun onSessionIdle(sessionId: String) {
        scope.launch {
            val busy = gate.withLock {
                (sessionId in draining).also { if (it) deferredIdle += sessionId }
            }
            if (!busy) drainSession(sessionId)
        }
    }

    fun hasPendingWakeupsNow(sessionId: String): Boolean =
        !mutableWatchesBySession.value[sessionId].isNullOrEmpty() || sessionId in pendingEventSessions

    suspend fun hasPendingWakeups(sessionId: String): Boolean {
        ensureInitialized()
        return gate.withLock {
            book.watches.any { it.sessionId == sessionId } ||
                book.pendingEvents.any { it.sessionId == sessionId }
        }
    }

    suspend fun drainSession(sessionId: String) {
        ensureInitialized()
        var haltedWatches: List<SessionWakeupWatch> = emptyList()
        var previous: TaskCheckpoint? = null
        val event = gate.withLock {
            if (sessionId in draining || sessionId in book.heldSessions) return
            previous = continuing[sessionId]
            val next = book.pendingEvents.firstOrNull { it.sessionId == sessionId } ?: return
            val count = book.autoWakeCounts[sessionId] ?: 0
            if (count >= autoWakeCap) {
                haltedWatches = book.watches.filter {
                    it.sessionId == sessionId && it.kind != SessionWakeupKind.PROCESS_EXIT
                }
                val dropIds = haltedWatches.mapTo(mutableSetOf()) { it.id }
                limitReached += sessionId
                book = book.copy(
                    watches = book.watches.filterNot { it.id in dropIds },
                    pendingEvents = book.pendingEvents.filterNot { it.sessionId == sessionId },
                )
                persistAndPublishLocked()
                null
            } else {
                continuing[sessionId] = mark(sessionId, next.watchId, next.label, WakeupTaskPhase.CONTINUING)
                persistAndPublishLocked()
                draining += sessionId
                next
            }
        }
        if (haltedWatches.isNotEmpty()) {
            cleanupRemovedWatches(haltedWatches)
        }
        if (event == null) return

        val result = try {
            wakeSession(sessionId, event)
        } catch (cancelled: CancellationException) {
            // Never acknowledge an interrupted delivery. Retry the same durable event ID only
            // when an explicit idle/retry signal arrives; history deduplicates accepted IDs.
            withContext(NonCancellable) {
                gate.withLock {
                    draining.remove(sessionId)
                    deferredIdle.remove(sessionId)
                    if (continuing[sessionId]?.watch == event.watchId) continuing.remove(sessionId)
                    if (book.pendingEvents.any { it.id == event.id }) {
                        mark(sessionId, event.watchId, event.label, WakeupTaskPhase.INTERRUPTED)
                        persistAndPublishLocked()
                    }
                }
            }
            throw cancelled
        } catch (_: Exception) {
            WakeDeliveryResult.BLOCKED
        }

        var missingWatches: List<SessionWakeupWatch> = emptyList()
        // A caller can be cancelled between accepting a run and acquiring the queue mutex.
        val retryIdle = withContext(NonCancellable) { gate.withLock {
            draining.remove(sessionId)
            if (result != WakeDeliveryResult.DISPATCHED) {
                continuing.remove(sessionId)
                if (result == WakeDeliveryResult.DEFERRED_BUSY) previous?.let { continuing[sessionId] = it }
                if (book.pendingEvents.any { it.id == event.id }) {
                    mark(sessionId, event.watchId, event.label,
                        if (result == WakeDeliveryResult.BLOCKED) WakeupTaskPhase.INTERRUPTED else WakeupTaskPhase.READY)
                    persistAndPublishLocked()
                }
            }
            when (result) {
                WakeDeliveryResult.DISPATCHED -> {
                    val nextCount = (book.autoWakeCounts[sessionId] ?: 0) + 1
                    book = book.copy(
                        pendingEvents = book.pendingEvents.filterNot { it.id == event.id },
                        autoWakeCounts = book.autoWakeCounts + (sessionId to nextCount),
                    )
                    persistAndPublishLocked()
                }
                WakeDeliveryResult.MISSING_SESSION -> {
                    missingWatches = book.watches.filter { it.sessionId == sessionId }
                    limitReached.remove(sessionId)
                    book = book.copy(
                        watches = book.watches.filterNot { it.sessionId == sessionId },
                        pendingEvents = book.pendingEvents.filterNot { it.sessionId == sessionId },
                        autoWakeCounts = book.autoWakeCounts - sessionId,
                    )
                    persistAndPublishLocked()
                }
                WakeDeliveryResult.DEFERRED_BUSY, WakeDeliveryResult.BLOCKED -> {
                    if (result == WakeDeliveryResult.BLOCKED) {
                        blockedEvents += event.id
                        val reason = wakeBlockReason?.invoke(sessionId)
                        if (reason != null) blockedReasons[event.id] = reason else blockedReasons.remove(event.id)
                    } else {
                        blockedEvents -= event.id
                        blockedReasons.remove(event.id)
                    }
                    publishWatchesLocked()
                }
            }
            deferredIdle.remove(sessionId) && result != WakeDeliveryResult.BLOCKED &&
                book.pendingEvents.any { it.sessionId == sessionId }
        } }
        if (retryIdle) onSessionIdle(sessionId)
        if (missingWatches.isNotEmpty()) {
            cleanupRemovedWatches(missingWatches)
        }
    }

    private suspend fun ensureInitialized() {
        if (!initialized) initialize()
    }

    private fun ensureLoadedLocked() {
        if (!loadedFromStore) {
            book = store.read()
            loadedFromStore = true
        }
    }

    private fun mark(session: String, watch: String, label: String, phase: WakeupTaskPhase): TaskCheckpoint {
        val group = book.trail.lastOrNull { it.session == session && it.watch == watch }?.group
            ?: continuing[session]?.group ?: watch
        val point = TaskCheckpoint(session, watch, group, label.take(80), phase, now())
        book = book.copy(trail = (book.trail + point).takeLast(256))
        return point
    }

    private fun recordReady(event: SessionWakeupEvent) {
        mark(event.sessionId, event.watchId, event.label, when {
            event.processLostAfterRestart -> WakeupTaskPhase.INTERRUPTED
            event.timedOut -> WakeupTaskPhase.TIMED_OUT
            event.exitCode != null && event.exitCode != 0 -> WakeupTaskPhase.FAILED
            else -> WakeupTaskPhase.READY
        })
    }

    suspend fun holdDelivery(session: String, hold: Boolean) {
        ensureInitialized()
        gate.withLock {
            val item = book.pendingEvents.firstOrNull { it.sessionId == session }
            val watch = book.watches.firstOrNull { it.sessionId == session }
            if (hold && item == null && watch == null) return
            val id = item?.watchId ?: watch?.id
            if (id != null) mark(session, id, item?.label ?: watch?.label.orEmpty(),
                if (hold) WakeupTaskPhase.HELD else WakeupTaskPhase.RESUMED)
            book = book.copy(heldSessions = if (hold) book.heldSessions + session else book.heldSessions - session)
            persistAndPublishLocked()
        }
        if (!hold) drainSession(session)
    }

    suspend fun finishContinuation(session: String, completed: Boolean) = gate.withLock {
        val row = continuing.remove(session) ?: return@withLock
        mark(session, row.watch, row.label, if (completed) WakeupTaskPhase.FINISHED else WakeupTaskPhase.INTERRUPTED)
        persistAndPublishLocked()
    }

    private var publishedEvents = emptySet<String>()
    private fun persistAndPublishLocked() {
        book.pendingEvents.filter { it.id !in publishedEvents }.forEach { event ->
            if (book.trail.lastOrNull { it.session == event.sessionId && it.watch == event.watchId }?.phase !in
                setOf(WakeupTaskPhase.READY, WakeupTaskPhase.FAILED, WakeupTaskPhase.INTERRUPTED, WakeupTaskPhase.TIMED_OUT))
                recordReady(event)
        }
        publishedEvents = book.pendingEvents.mapTo(mutableSetOf()) { it.id }
        val live = book.pendingEvents.map { it.sessionId }.toSet() + book.watches.map { it.sessionId }
        book = book.copy(heldSessions = book.heldSessions.intersect(live))
        store.write(book)
        pendingEventSessions = book.pendingEvents.mapTo(mutableSetOf()) { it.sessionId }
        publishWatchesLocked()
    }

    private fun publishWatchesLocked() {
        val grouped = book.watches
            .groupBy { it.sessionId }
            .mapValues { (_, items) ->
                items.sortedWith(
                    compareBy<SessionWakeupWatch>(
                        {
                            when (it.kind) {
                                SessionWakeupKind.CONDITION_WATCH, SessionWakeupKind.PROCESS_EXIT -> 0
                                else -> 1
                            }
                        },
                        { it.triggerAtMs ?: Long.MAX_VALUE },
                    ),
                ).map { it.toSummary(watchTelemetry[it.id]) }
            }
        // Do not disappear between process exit and admission of the continuation. Keep the
        // observation list separate from the durable registration list used to arm timers.
        val liveEventIds = book.pendingEvents.map { it.id }.toSet()
        blockedEvents.retainAll(liveEventIds)
        blockedReasons.keys.retainAll(liveEventIds)
        val displayed = grouped.toMutableMap()
        book.pendingEvents.groupBy { it.sessionId }.forEach { (session, events) ->
            val pending = events.map { event ->
                SessionWakeupSummary(
                    event.id, event.kind, event.label, null, event.terminalSessionId, 0,
                    awaitingDelivery = true,
                    blocked = event.id in blockedEvents,
                    blockedReasonRes = blockedReasons[event.id],
                )
            }
            displayed[session] = pending + grouped[session].orEmpty()
        }
        mutableTimeline.value = book.trail.groupBy { it.session }
        mutableWatchesBySession.value = displayed.mapValues { (session, rows) ->
            if (session in book.heldSessions) rows.map { it.copy(held = true) } else rows
        }
        mutableLimitReached.value = limitReached.toSet()
    }

    private suspend fun launchConditionWatchLoop(watch: SessionWakeupWatch) {
        val spec = watch.watchSpec ?: return
        val intervalMs = pollIntervalMs(watch.intervalSeconds ?: DEFAULT_WATCH_INTERVAL_SECONDS)
        var oldJob: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var checks = 0
            var consecutiveErrors = 0
            var lastOutputTail: String? = null
            while (true) {
                val remainingMs = spec.expiresAtMs - now()
                if (remainingMs <= 0L) {
                    completeConditionWatch(
                        watchId = watch.id,
                        timedOut = true,
                        reason = "Watch timed out before condition was met",
                        outputTail = lastOutputTail,
                        checkCount = checks,
                    )
                    break
                }
                delay(minOf(intervalMs, remainingMs).coerceAtLeast(50L))
                val stillActive = gate.withLock { book.watches.any { it.id == watch.id } }
                if (!stillActive) break
                if (now() >= spec.expiresAtMs) continue

                val result = executeProbe(watch)
                checks++
                if (now() >= spec.expiresAtMs) continue
                if (result.outputText.isNotBlank()) {
                    lastOutputTail = result.outputText.takeLast(4_000)
                }
                val reason = runCatching { evaluateWatchCondition(spec, result) }.getOrNull()
                if (reason != null) {
                    completeConditionWatch(
                        watchId = watch.id,
                        timedOut = false,
                        reason = reason,
                        outputTail = result.outputText,
                        checkCount = checks,
                    )
                    break
                }
                if (result.isError && spec.triggerMode != WatchTriggerMode.ERROR) {
                    consecutiveErrors++
                    if (consecutiveErrors >= MAX_WATCH_CONSECUTIVE_ERRORS) {
                        val err = result.errorMessage?.takeIf { it.isNotBlank() } ?: "unknown error"
                        completeConditionWatch(
                            watchId = watch.id,
                            timedOut = false,
                            reason = "Probe failed $consecutiveErrors consecutive times: $err",
                            outputTail = result.outputText,
                            checkCount = checks,
                        )
                        break
                    }
                } else {
                    consecutiveErrors = 0
                }
                gate.withLock {
                    if (book.watches.any { it.id == watch.id }) {
                        watchTelemetry[watch.id] = WatchLiveTelemetry(lastCheckedAtMs = now(), checkCount = checks)
                        publishWatchesLocked()
                    }
                }
            }
        }
        gate.withLock {
            if (book.watches.none { it.id == watch.id }) {
                job.cancel()
                return
            }
            oldJob = watchJobs.put(watch.id, job)
        }
        oldJob?.cancel()
        job.start()
    }

    private suspend fun executeProbe(watch: SessionWakeupWatch): WatchProbeResult {
        val spec = watch.watchSpec ?: return WatchProbeResult("", isError = true, errorMessage = "Missing watch spec")
        return try {
            when (spec.probeKind) {
                WatchProbeKind.TOOL -> {
                    val runner = runToolProbe ?: return WatchProbeResult("", isError = true, errorMessage = "Tool probe unavailable")
                    val toolKey = spec.toolKey ?: return WatchProbeResult("", isError = true, errorMessage = "Missing tool key")
                    runner(watch.sessionId, toolKey, spec.toolArgsJson ?: "{}")
                }
                WatchProbeKind.HTTP -> {
                    val runner = runHttpProbe ?: return WatchProbeResult("", isError = true, errorMessage = "HTTP probe unavailable")
                    val url = spec.url ?: return WatchProbeResult("", isError = true, errorMessage = "Missing watch URL")
                    runner(url)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val msg = error.message ?: error.javaClass.simpleName
            WatchProbeResult(outputText = msg, isError = true, errorMessage = msg.take(400))
        }
    }

    private suspend fun completeConditionWatch(
        watchId: String,
        timedOut: Boolean,
        reason: String,
        outputTail: String?,
        checkCount: Int,
    ) {
        val sessionToDrain: String
        val cancelledWatches: List<SessionWakeupWatch>
        val jobsToCancel: List<Job>
        gate.withLock {
            val watch = book.watches.firstOrNull { it.id == watchId } ?: return
            sessionToDrain = watch.sessionId
            val pair = completeConditionWatchLocked(watch, timedOut, reason, outputTail, checkCount)
            cancelledWatches = pair.first
            jobsToCancel = pair.second
        }
        // The winning polling loop is one of the removed jobs. Cancelling it here would
        // abort the next real suspension (alarm cleanup, presence update or chat dispatch).
        val delivering = currentCoroutineContext()[Job]
        jobsToCancel.filterNot { it === delivering }.forEach { it.cancel() }
        runCatching { scheduler.cancel(watchId) }
        syncMonitor(watchPresenceId(watchId))
        cancelledWatches.forEach { dropped ->
            if (dropped.triggerAtMs != null) runCatching { scheduler.cancel(dropped.id) }
            dropped.monitorId()?.let { syncMonitor(it) }
        }
        drainSession(sessionToDrain)
    }

    private fun completeConditionWatchLocked(
        watch: SessionWakeupWatch,
        timedOut: Boolean,
        reason: String,
        outputTail: String?,
        checkCount: Int,
    ): Pair<List<SessionWakeupWatch>, List<Job>> {
        val jobs = mutableListOf<Job>()
        watchJobs.remove(watch.id)?.let(jobs::add)
        watchTelemetry.remove(watch.id)
        val remaining = book.watches.filterNot { it.id == watch.id }
        val toDrop = if (!timedOut && watch.cancelCondition == WakeupCancelCondition.ANY_EVENT) {
            remaining.filter {
                it.sessionId == watch.sessionId && it.cancelCondition == WakeupCancelCondition.ANY_EVENT
            }
        } else emptyList()
        val dropIds = toDrop.mapTo(mutableSetOf()) { it.id }
        toDrop.forEach { dropped ->
            watchJobs.remove(dropped.id)?.let(jobs::add)
            watchTelemetry.remove(dropped.id)
        }
        val event = SessionWakeupEvent(
            id = UUID.randomUUID().toString(),
            sessionId = watch.sessionId,
            watchId = watch.id,
            kind = SessionWakeupKind.CONDITION_WATCH,
            label = watch.label,
            prompt = watch.prompt,
            createdAtMs = now(),
            outputTail = outputTail?.takeLast(4_000),
            triggerReason = reason,
            timedOut = timedOut,
            checkCount = checkCount,
            originCallId = watch.originCallId,
        )
        book = book.copy(
            watches = remaining.filterNot { it.id in dropIds },
            pendingEvents = book.pendingEvents + event,
        )
        persistAndPublishLocked()
        return toDrop to jobs
    }

    private suspend fun cleanupRemovedWatches(removed: List<SessionWakeupWatch>) {
        if (removed.isEmpty()) return
        val (remainingTerminals, jobsToCancel) = gate.withLock {
            val jobs = removed.mapNotNull { watch ->
                watchTelemetry.remove(watch.id)
                watchJobs.remove(watch.id)
            }
            book.watches.filter { it.kind == SessionWakeupKind.PROCESS_EXIT }.mapNotNull { it.terminalSessionId }.toSet() to jobs
        }
        jobsToCancel.forEach { it.cancel() }
        removed.forEach { watch ->
            if (watch.triggerAtMs != null) {
                runCatching { scheduler.cancel(watch.id) }
            }
            val tid = watch.terminalSessionId
            if (tid != null && tid !in remainingTerminals && watch.kind == SessionWakeupKind.PROCESS_EXIT) {
                unobserveProcessExit?.invoke(tid)
            }
        }
        removed.mapNotNull { it.monitorId() }.distinct().forEach { syncMonitor(it) }
    }

    private fun SessionWakeupWatch.monitorId(): String? = when (kind) {
        SessionWakeupKind.TIMER -> null
        SessionWakeupKind.CONDITION_WATCH -> watchPresenceId(id)
        else -> terminalSessionId?.let(::processPresenceId)
    }

    // Registration, cancellation and exit can race. Resolve the current owner when the
    // presentation slot is acquired, and never hold the coordinator gate across Android IO.
    private val monitorGate = Mutex()
    private suspend fun syncMonitor(token: String) = monitorGate.withLock {
        val watch = gate.withLock {
            val matching = book.watches.filter { it.monitorId() == token }
            matching.lastOrNull { it.kind != SessionWakeupKind.PROCESS_HEARTBEAT } ?: matching.lastOrNull()
        }
        runCatching {
            if (watch == null) presence.finish(token, null)
            else presence.update(token, ChatTaskProgress.BackgroundWait(watch.label,
                alarmOnly = watch.kind == SessionWakeupKind.PROCESS_HEARTBEAT), ChatTaskRunMeta(watch.sessionId))
        }
        Unit
    }
}
