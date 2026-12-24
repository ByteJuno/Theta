package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.terminal.TerminalSessionExitEvent
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private val observeProcessExit: ((String, (TerminalSessionExitEvent) -> Unit) -> Unit)? = null,
    private val unobserveProcessExit: ((String) -> Unit)? = null,
    private val isProcessRunning: ((String) -> Boolean)? = null,
    private val readProcessTail: ((String) -> String?)? = null,
    private val presence: ChatTaskPresence = ChatTaskPresence.None,
    private val wakeSession: suspend (String, SessionWakeupEvent) -> WakeDeliveryResult,
) {
    private val gate = Mutex()
    private var loadedFromStore = false
    private var initialized = false
    private var book = SessionWakeupBook()
    private val draining = mutableSetOf<String>()
    private val limitReached = mutableSetOf<String>()
    @Volatile private var pendingEventSessions: Set<String> = emptySet()
    private val mutableWatchesBySession = MutableStateFlow<Map<String, List<SessionWakeupSummary>>>(emptyMap())
    val watchesBySession: StateFlow<Map<String, List<SessionWakeupSummary>>> = mutableWatchesBySession.asStateFlow()
    private val mutableLimitReached = MutableStateFlow<Set<String>>(emptySet())
    val autoWakeLimitReached: StateFlow<Set<String>> = mutableLimitReached.asStateFlow()

    suspend fun initialize() {
        val overdueTimers = mutableListOf<String>()
        val futureTimers = mutableListOf<SessionWakeupWatch>()
        val sessionsToDrain = mutableSetOf<String>()
        val lostPresenceIds = mutableListOf<String>()
        val activePresence = mutableListOf<Pair<String, String>>()
        val toReobserve = mutableListOf<String>()
        val toCancel = mutableListOf<String>()

        gate.withLock {
            if (initialized) return
            initialized = true
            val loaded = if (loadedFromStore) book else store.read().also { loadedFromStore = true }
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
                                )
                                sessionsToDrain += watch.sessionId
                            }
                        } else {
                            survivingWatches += watch
                            if (watch.kind == SessionWakeupKind.PROCESS_EXIT) {
                                toReobserve += tid
                                activePresence += tid to watch.label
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
                }
            }
            newEvents.forEach { sessionsToDrain += it.sessionId }
            loaded.autoWakeCounts.filterValues { it >= autoWakeCap }.keys.forEach { limitReached += it }
            book = loaded.copy(watches = survivingWatches, pendingEvents = newEvents)
            persistAndPublishLocked()
        }

        toCancel.forEach { runCatching { scheduler.cancel(it) } }
        lostPresenceIds.distinct().forEach { releaseProcessPresence(it) }
        toReobserve.distinct().forEach { tid ->
            observeProcessExit?.invoke(tid) { exit -> scope.launch { onProcessExited(exit) } }
        }
        activePresence.forEach { (tid, label) -> updateProcessPresence(tid, label) }
        futureTimers.forEach { runCatching { scheduler.schedule(it) } }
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
    ): String? {
        ensureInitialized()
        if (!notifyOnExit && notifyAfterSeconds == null) return null
        require(notifyAfterSeconds == null || notifyAfterSeconds in MIN_SESSION_WAKEUP_DELAY_SECONDS..MAX_SESSION_WAKEUP_DELAY_SECONDS) {
            "notifyAfterSeconds must be within $MIN_SESSION_WAKEUP_DELAY_SECONDS..$MAX_SESSION_WAKEUP_DELAY_SECONDS"
        }
        val cleanLabel = sanitizeWakeupLabel(label, terminalSessionId)
        val cleanPrompt = wakeupPrompt.orEmpty().trim().take(2_000)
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
                )
                added += heartbeatWatch!!
            }
            book = book.copy(watches = book.watches + added)
            persistAndPublishLocked()
        }

        heartbeatWatch?.let { runCatching { scheduler.schedule(it) } }
        if (exitWatch != null) {
            updateProcessPresence(terminalSessionId, cleanLabel)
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
        )
        gate.withLock {
            val existingCount = book.watches.count { it.sessionId == sessionId }
            require(existingCount < MAX_WAKEUPS_PER_SESSION) {
                "Too many pending wakeups for this session (limit $MAX_WAKEUPS_PER_SESSION)"
            }
            book = book.copy(watches = book.watches + watch)
            persistAndPublishLocked()
        }
        runCatching { scheduler.schedule(watch) }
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

        gate.withLock {
            val matching = book.watches.filter { it.terminalSessionId == exit.sessionId }
            if (matching.isEmpty()) return
            val primaryBySession = matching.groupBy { it.sessionId }
            val removeIds = matching.mapTo(mutableSetOf()) { it.id }
            cancelIds += matching.filter { it.triggerAtMs != null }.map { it.id }
            val newEvents = book.pendingEvents.toMutableList()

            for ((sessionId, watches) in primaryBySession) {
                affectedSessions += sessionId
                if (exit.stoppedExplicitly) continue
                val fallback = book.watches.filter {
                    it.sessionId == sessionId && it.id !in removeIds && it.cancelCondition == WakeupCancelCondition.ANY_EVENT
                }
                removeIds += fallback.map { it.id }
                cancelIds += fallback.filter { it.triggerAtMs != null }.map { it.id }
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
                )
                shouldDrain += sessionId
            }

            book = book.copy(
                watches = book.watches.filterNot { it.id in removeIds },
                pendingEvents = newEvents,
            )
            persistAndPublishLocked()
        }

        unobserveProcessExit?.invoke(exit.sessionId)
        releaseProcessPresence(exit.sessionId)
        cancelIds.distinct().forEach { runCatching { scheduler.cancel(it) } }
        shouldDrain.forEach { drainSession(it) }
    }

    suspend fun onTimerFired(watchId: String) {
        ensureInitialized()
        var reschedule: SessionWakeupWatch? = null
        var drainTarget: String? = null
        val cancelIds = mutableListOf<String>()

        gate.withLock {
            val watch = book.watches.firstOrNull { it.id == watchId } ?: return
            val currentTime = now()
            when (watch.kind) {
                SessionWakeupKind.PROCESS_HEARTBEAT -> {
                    val remainingWatches = book.watches.filterNot { it.id == watch.id }
                    val tid = watch.terminalSessionId
                    if (tid == null || isProcessRunning?.invoke(tid) != true) {
                        book = book.copy(watches = remainingWatches)
                        persistAndPublishLocked()
                        return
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
                    )
                    val toDrop = if (watch.cancelCondition == WakeupCancelCondition.ANY_EVENT) {
                        updatedWatches.filter {
                            it.sessionId == watch.sessionId && it.id != watch.id &&
                                it.cancelCondition == WakeupCancelCondition.ANY_EVENT
                        }
                    } else emptyList()
                    cancelIds += toDrop.filter { it.triggerAtMs != null }.map { it.id }
                    val dropIds = toDrop.mapTo(mutableSetOf()) { it.id }
                    book = book.copy(
                        watches = updatedWatches.filterNot { it.id in dropIds },
                        pendingEvents = book.pendingEvents + event,
                    )
                    drainTarget = watch.sessionId
                    persistAndPublishLocked()
                }
                SessionWakeupKind.PROCESS_EXIT -> return
            }
        }

        cancelIds.distinct().forEach { runCatching { scheduler.cancel(it) } }
        reschedule?.let { runCatching { scheduler.schedule(it) } }
        drainTarget?.let { drainSession(it) }
    }

    suspend fun triggerNow(sessionId: String, watchId: String) {
        ensureInitialized()
        val watch = gate.withLock {
            book.watches.firstOrNull { it.sessionId == sessionId && it.id == watchId }
        } ?: return
        if (watch.kind == SessionWakeupKind.PROCESS_EXIT) {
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
            val match = book.watches.firstOrNull { it.sessionId == sessionId && it.id == watchId } ?: return false
            book = book.copy(watches = book.watches.filterNot { it.id == watchId })
            persistAndPublishLocked()
            match
        }
        cleanupRemovedWatches(listOf(removed))
        return true
    }

    suspend fun cancelAllForSession(sessionId: String): Int {
        val removed = gate.withLock {
            ensureLoadedLocked()
            val matches = book.watches.filter { it.sessionId == sessionId }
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
        cancelAllForSession(sessionId)
    }

    suspend fun onSessionDeleted(sessionId: String) {
        val removed = gate.withLock {
            ensureLoadedLocked()
            val matches = book.watches.filter { it.sessionId == sessionId }
            limitReached.remove(sessionId)
            book = book.copy(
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
        scope.launch { drainSession(sessionId) }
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
        val event = gate.withLock {
            if (sessionId in draining) return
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
            gate.withLock { draining.remove(sessionId) }
            throw cancelled
        } catch (_: Exception) {
            WakeDeliveryResult.BLOCKED
        }

        var missingWatches: List<SessionWakeupWatch> = emptyList()
        gate.withLock {
            draining.remove(sessionId)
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
                WakeDeliveryResult.DEFERRED_BUSY, WakeDeliveryResult.BLOCKED -> Unit
            }
        }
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

    private fun persistAndPublishLocked() {
        store.write(book)
        pendingEventSessions = book.pendingEvents.mapTo(mutableSetOf()) { it.sessionId }
        val grouped = book.watches
            .groupBy { it.sessionId }
            .mapValues { (_, items) ->
                items.sortedBy { it.triggerAtMs ?: Long.MAX_VALUE }.map { it.toSummary() }
            }
        mutableWatchesBySession.value = grouped
        mutableLimitReached.value = limitReached.toSet()
    }

    private suspend fun cleanupRemovedWatches(removed: List<SessionWakeupWatch>) {
        if (removed.isEmpty()) return
        val remainingTerminals = gate.withLock {
            book.watches.mapNotNull { it.terminalSessionId }.toSet()
        }
        removed.forEach { watch ->
            if (watch.triggerAtMs != null) {
                runCatching { scheduler.cancel(watch.id) }
            }
            val tid = watch.terminalSessionId
            if (tid != null && tid !in remainingTerminals && watch.kind == SessionWakeupKind.PROCESS_EXIT) {
                unobserveProcessExit?.invoke(tid)
                releaseProcessPresence(tid)
            }
        }
    }

    private suspend fun updateProcessPresence(terminalSessionId: String, label: String) {
        runCatching { presence.update(presenceToken(terminalSessionId), ChatTaskProgress.BackgroundWait(label)) }
    }

    private suspend fun releaseProcessPresence(terminalSessionId: String) {
        runCatching { presence.finish(presenceToken(terminalSessionId), null) }
    }

    private fun presenceToken(terminalSessionId: String) = "wakeup-bg:$terminalSessionId"
}
