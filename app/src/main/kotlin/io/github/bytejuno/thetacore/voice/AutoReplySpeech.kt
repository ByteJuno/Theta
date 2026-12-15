package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Message
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.chat.ChatState

/** A completion can be spoken once, after this surface observed its active run. */
internal class AutoReplySpeech {
    private var observed: Pair<String, String>? = null

    fun next(state: ChatState, eligible: Boolean): Message? {
        val session = state.sessionId
        if (!eligible || session == null) {
            observed = null
            return null
        }
        if (state.active) {
            observed = state.executionId?.let { session to it }
            return null
        }
        val completed = observed
        observed = null
        if (completed == null || completed.first != session || completed.second != state.completedSpeechExecution)
            return null
        return state.messages.lastOrNull()?.takeIf { message ->
            message.role == Role.ASSISTANT && message.parts.none { it is ContentPart.ToolCall } &&
                message.parts.any { it is ContentPart.Text && it.text.isNotBlank() }
        }
    }
}
