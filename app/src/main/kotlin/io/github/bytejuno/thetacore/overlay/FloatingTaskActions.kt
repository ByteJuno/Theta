package io.github.bytejuno.thetacore.overlay

import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.chat.OutputTaskProgress
import io.github.bytejuno.thetacore.sdk.TaskPhase

/** Mirror the promoted observer when possible, even when a different chat is open. */
internal fun ChatState.monitorProgress(promoted: String?): OutputTaskProgress? {
    val token = promoted?.takeIf { it in monitorSessions } ?: monitorSessions.keys.lastOrNull() ?: return null
    return OutputTaskProgress(token, TaskPhase.TOOL, null)
}

/** A stale window must never cancel a newer execution or another session's saved step. */
internal fun stopFloatingTask(task: FloatingTask, sessionId: String?, state: ChatState, stop: (String?, String?, String?) -> Unit) {
    if (task.monitoring) return
    if (state.executionId == task.taskId || task.taskId in state.activeExecutionIds.values) stop(task.taskId, null, null)
    else if (task.needsAttention && sessionId != null && state.sessionId == sessionId &&
        !state.active && state.pending) {
        val attention = floatingAttention(state)
        if (attention?.taskId == task.taskId) stop(null, sessionId, attention.requestId)
    }
}
