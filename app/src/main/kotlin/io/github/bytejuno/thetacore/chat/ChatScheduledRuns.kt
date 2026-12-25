package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.automation.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ScheduledSessionBusyException : Exception("Reusable scheduled task session is currently busy")

internal data class ScheduledChatContext(
    val model: OpenAiRunSnapshot,
    val prompts: ChatPromptSnapshot,
    val presence: ChatTaskPresence,
    val archive: io.github.bytejuno.thetacore.agent.ledger.TaskArchiveKey,
    val completion: CompletableDeferred<ScheduledOutcome> = CompletableDeferred(),
    val scheduledTools: Set<String> = emptySet(),
    val onCancelledOutcome: (ScheduledOutcome) -> Unit = {},
    val toolScope: TaskToolScope = TaskToolScope(),
    val reuseSession: Boolean = false,
    val reuseSessionId: String? = null,
    val projectGroup: io.github.bytejuno.thetacore.agent.ledger.SessionGroup? = null,
)

internal class ChatScheduledRuns(
    private val gate: Mutex,
    private val state: StateFlow<ChatState>,
    private val bind: suspend (String, ScheduledChatContext, (String) -> Unit) -> String,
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
                execution = bind(text, admittedContext) { session = it }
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
