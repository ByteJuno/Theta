package io.github.bytejuno.thetacore.chat

import kotlinx.coroutines.withTimeout

/** Immutable presentation payload; deliberately owns neither a history handle nor the owner gate. */
internal data class ChatRunPublication(
    val presence: ChatTaskPresence,
    val sessionId: String,
    val executionId: String,
    val state: ChatState,
    val notice: Int,
    val attention: Boolean,
) {
    suspend fun deliver(diagnostic: (Throwable) -> Unit) {
        try {
            // Cleanup runs NonCancellable, but optional notification delivery must be bounded.
            // Never retry: an observer may have presented the result before throwing.
            withTimeout(5_000) { presence.result(sessionId, executionId, state, notice, attention) }
        } catch (error: Exception) {
            diagnostic(error)
        }
    }
}
