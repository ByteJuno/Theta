package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.automation.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ScheduledChatContext(val model: OpenAiRunSnapshot, val prompts: ChatPromptSnapshot,
    val presence: ChatTaskPresence)

/** Overrides belong to this admitted run only, never to global model/persona settings. */
internal class ChatRunOverrides {
    var scheduled: ScheduledChatContext? = null
    fun presence(fallback: ChatTaskPresence) = scheduled?.presence ?: fallback
    suspend fun prompts(fallback: suspend () -> ChatPromptSnapshot) = scheduled?.prompts ?: fallback()
}

internal class ChatScheduledRuns(
    private val gate: Mutex,
    private val state: StateFlow<ChatState>,
    private val bind: suspend (String, ScheduledChatContext, (String) -> Unit) -> Unit,
    private val stop: (String) -> Job,
) {
    suspend fun run(text: String, context: ScheduledChatContext, admitted: suspend () -> Boolean,
        bound: suspend (String) -> Unit): ScheduledOutcome {
        var execution: String? = null
        var session: String? = null
        try {
            val accepted = gate.withLock {
                val current = state.value
                if (current.active || current.pending || current.records.values.any { it.pending != null }) return@withLock false
                check(admitted())
                bind(text, context) { session = it }
                execution = requireNotNull(state.value.executionId)
                bound(requireNotNull(session))
                true
            }
            if (!accepted) return ScheduledOutcome(ScheduledStatus.BUSY)
            val result = state.first { !it.active || it.executionId != execution }
            if (result.sessionId != session) return ScheduledOutcome(ScheduledStatus.ATTENTION)
            val rejected = result.records.values.any { it.state == Status.REJECTED || it.recoveryPending ||
                it.result?.effect == io.github.bytejuno.thetacore.agent.ledger.Effect.UNKNOWN ||
                it.receipts.any { receipt -> receipt.decision == io.github.bytejuno.thetacore.agent.ledger.Decision.DENY } }
            val status = when {
                rejected || result.pending -> ScheduledStatus.ATTENTION
                result.result?.state == io.github.bytejuno.thetacore.agent.run.RunState.COMPLETED -> ScheduledStatus.COMPLETE
                result.error != null -> ScheduledStatus.FAILED
                else -> ScheduledStatus.ATTENTION
            }
            val summary = result.messages.lastOrNull { it.role == io.github.bytejuno.thetacore.agent.protocol.Role.ASSISTANT }
                ?.parts?.filterIsInstance<io.github.bytejuno.thetacore.agent.protocol.ContentPart.Text>()
                ?.joinToString("") { it.text }.orEmpty().take(2000)
            return ScheduledOutcome(status, summary)
        } finally {
            // WorkManager cancellation must stop precisely this run, not an interactive successor.
            execution?.let { token -> withContext(NonCancellable) {
                stop(token).join()
                state.first { it.executionId != token }
            } }
        }
    }
}
