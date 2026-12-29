package io.github.bytejuno.thetacore.chat

// Holding delivery keeps the observer alive. Timers and queued results do not poll.
internal val SessionWakeupSummary.isMonitoring: Boolean
    get() = !awaitingDelivery && !blocked && kind != SessionWakeupKind.TIMER

internal fun processPresenceId(terminal: String) = "wakeup-bg:$terminal"
internal fun watchPresenceId(watch: String) = "wakeup-watch:$watch"

internal fun ChatState.withSessionWatches(all: Map<String, List<SessionWakeupSummary>>): ChatState {
    val selected = sessionId?.let(all::get).orEmpty()
    val monitors = buildMap<String, String> {
        all.forEach { (session, tasks) ->
            for (task in tasks) if (task.isMonitoring) {
                val token = task.terminalSessionId?.let(::processPresenceId) ?: watchPresenceId(task.id)
                if (task.kind != SessionWakeupKind.PROCESS_HEARTBEAT || token !in this) put(token, session)
            }
        }
    }
    val monitoring = all.filterValues { tasks -> tasks.any { it.isMonitoring } }.keys
    if (pendingWakeups == selected && monitoringSessionIds == monitoring && monitorSessions == monitors) return this
    return copy(pendingWakeups = selected, monitoringSessionIds = monitoring, monitorSessions = monitors)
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
