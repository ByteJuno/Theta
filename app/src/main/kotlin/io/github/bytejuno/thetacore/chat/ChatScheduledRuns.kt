package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.automation.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ScheduledChatContext(val model: OpenAiRunSnapshot, val prompts: ChatPromptSnapshot,
    val presence: ChatTaskPresence, val completion: CompletableDeferred<ScheduledOutcome> = CompletableDeferred())

/** Overrides belong to this admitted run only, never to global model/persona settings. */
internal class ChatRunOverrides {
    var scheduled: ScheduledChatContext? = null
    fun presence(fallback: ChatTaskPresence) = scheduled?.presence ?: fallback
    suspend fun prompts(fallback: suspend () -> ChatPromptSnapshot) = scheduled?.prompts ?: fallback()
    fun finished(host: io.github.bytejuno.thetacore.plugin.HostToolExecutionService?,
        history: io.github.bytejuno.thetacore.agent.run.SqliteRunHistory?,
        identity: io.github.bytejuno.thetacore.agent.run.RunIdentity, error: Int?) {
        scheduled?.completion?.complete(scheduledOutcome(host, history, identity, error))
    }
}

internal class ChatScheduledRuns(
    private val gate: Mutex,
    private val state: StateFlow<ChatState>,
    private val bind: suspend (String, ScheduledChatContext, (String) -> Unit) -> Unit,
    private val stop: (String) -> Job,
) {
    suspend fun run(text: String, context: ScheduledChatContext, admitted: suspend () -> Boolean,
        bound: suspend (String) -> Unit): ScheduledOutcome {
        val admittedContext = context.copy(completion = CompletableDeferred())
        var execution: String? = null
        var session: String? = null
        try {
            val accepted = gate.withLock {
                val current = state.value
                if (current.active || current.pending || current.records.values.any { it.pending != null }) return@withLock false
                check(admitted())
                bind(text, admittedContext) { session = it }
                execution = requireNotNull(state.value.executionId)
                bound(requireNotNull(session))
                true
            }
            if (!accepted) return ScheduledOutcome(ScheduledStatus.BUSY)
            return admittedContext.completion.await()
        } finally {
            // WorkManager cancellation must stop precisely this run, not an interactive successor.
            execution?.let { token -> withContext(NonCancellable) {
                stop(token).join()
                state.first { it.executionId != token }
            } }
        }
    }
}
