package io.github.bytejuno.thetacore.chat

// Holding delivery keeps the observer alive. Timers and queued results do not poll.
internal val SessionWakeupSummary.isMonitoring: Boolean
    get() = !awaitingDelivery && !blocked && kind != SessionWakeupKind.TIMER

internal fun ChatState.withSessionWatches(all: Map<String, List<SessionWakeupSummary>>): ChatState {
    val selected = sessionId?.let(all::get).orEmpty()
    val monitoring = all.filterValues { tasks -> tasks.any { it.isMonitoring } }.keys
    if (pendingWakeups == selected && monitoringSessionIds == monitoring) return this
    return copy(pendingWakeups = selected, monitoringSessionIds = monitoring)
}

/** Presentation state only. Keep execution IDs authoritative for stop, delete and export. */
internal val ChatState.runningSessionIds: Set<String>
    get() = buildSet {
        addAll(activeSessionIds)
        addAll(monitoringSessionIds)
        if (active || pendingWakeups.any { it.isMonitoring }) sessionId?.let { add(it) }
    }

internal fun ChatState.isExecuting(id: String): Boolean =
    id in activeSessionIds || (sessionId == id && active)
