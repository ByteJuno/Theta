package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.automation.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ScheduledChatContext(val model: OpenAiRunSnapshot, val prompts: ChatPromptSnapshot,
    val presence: ChatTaskPresence, val completion: CompletableDeferred<ScheduledOutcome> = CompletableDeferred(),
    val scheduledTools: Set<String> = emptySet(),
    val onCancelledOutcome: (ScheduledOutcome) -> Unit = {}, val toolScope: TaskToolScope = TaskToolScope())

internal class ChatScheduledRuns(
    private val gate: Mutex,
    private val state: StateFlow<ChatState>,
    private val hasActiveRuns: () -> Boolean,
    private val bind: suspend (String, ScheduledChatContext, Boolean, (String) -> Unit) -> String,
    private val stop: (String) -> Job,
) {
    suspend fun run(text: String, context: ScheduledChatContext, admitted: suspend () -> Boolean,
        bound: suspend (String) -> Unit): ScheduledOutcome {
        val admittedContext = context.copy(completion = CompletableDeferred())
        var execution: String? = null
        var session: String? = null
        try {
            gate.withLock {
                check(admitted())
                val current = state.value
                val showInUi = !hasActiveRuns() && !current.pending && current.records.values.none { it.pending != null }
                execution = bind(text, admittedContext, showInUi) { session = it }
                bound(requireNotNull(session))
            }
            return admittedContext.completion.await()
        } finally {
            val cancelled = !currentCoroutineContext().isActive
            // WorkManager cancellation must stop precisely this run, not an interactive successor.
            execution?.let { token -> withContext(NonCancellable) {
                stop(token).join()
                state.first { token !in it.activeExecutionIds.values && it.executionId != token }
                // The owner publishes idle just before the persisted outcome, both under gate.
                // Synchronize with that publication rather than guessing from the idle event.
                if (cancelled) gate.withLock {
                    if (admittedContext.completion.isCompleted && !admittedContext.completion.isCancelled) {
                        context.onCancelledOutcome(admittedContext.completion.await())
                    }
                }
            } }
        }
    }
}
