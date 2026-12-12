package io.github.bytejuno.thetacore.overlay

import io.github.bytejuno.thetacore.chat.ChatState

/** A stale window must never cancel a newer execution or another session's saved step. */
internal fun stopFloatingTask(task: FloatingTask, sessionId: String?, state: ChatState, stop: (String?, String?, String?) -> Unit) {
    if (state.executionId == task.taskId || task.taskId in state.activeExecutionIds.values) stop(task.taskId, null, null)
    else if (task.needsAttention && sessionId != null && state.sessionId == sessionId &&
        !state.active && state.pending) {
        val attention = floatingAttention(state)
        if (attention?.taskId == task.taskId) stop(null, sessionId, attention.requestId)
    }
}
