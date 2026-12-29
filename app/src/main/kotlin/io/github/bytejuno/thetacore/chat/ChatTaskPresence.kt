package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Status

internal sealed interface ChatTaskProgress {
    data object Model : ChatTaskProgress
    data class Tool(val name: String, val builtinToolKey: String? = null) : ChatTaskProgress
    data class BackgroundWait(val label: String, val alarmOnly: Boolean = false) : ChatTaskProgress
    data object Approval : ChatTaskProgress
    data object Recovery : ChatTaskProgress
}

internal fun InvocationRecord.toolProgress() = ChatTaskProgress.Tool(input.modelName, input.definition?.builtinToolKey)

internal fun <T : Any> selectPresenceId(tasks: Map<String, T>, control: String?, preferred: String?,
    current: String?, monitor: (T) -> Boolean): String? {
    if (control != null && control in tasks) return control
    for (id in listOfNotNull(preferred, current)) if (tasks[id]?.let(monitor) == false) return id
    return tasks.entries.lastOrNull { !monitor(it.value) }?.key ?: tasks.keys.lastOrNull()
}

internal fun taskProgress(records: Collection<InvocationRecord>): ChatTaskProgress = when {
    records.any { it.state == Status.RUNNING && it.pending == null } ->
        records.first { it.state == Status.RUNNING && it.pending == null }.toolProgress()
    records.any { it.state == Status.READY } -> ChatTaskProgress.Model
    records.any { it.pending != null } -> ChatTaskProgress.Approval
    records.any { it.recoveryPending } -> ChatTaskProgress.Recovery
    else -> ChatTaskProgress.Model
}

internal data class ChatTaskRunMeta(
    val sessionId: String? = null,
    val title: String? = null,
)

internal interface ChatTaskPresence {
    suspend fun update(executionId: String, progress: ChatTaskProgress)
    suspend fun update(executionId: String, progress: ChatTaskProgress, meta: ChatTaskRunMeta?) = update(executionId, progress)
    /** Ordered resource release under the owner gate: must not re-enter chat operations. */
    suspend fun finish(executionId: String, waiting: ChatTaskProgress?)
    /** Optional presentation after finalization, outside the owner gate; failure never retries a run. */
    suspend fun result(sessionId: String, executionId: String, state: ChatState, notice: Int, attention: Boolean) = Unit

    object None : ChatTaskPresence {
        override suspend fun update(executionId: String, progress: ChatTaskProgress) = Unit
        override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) = Unit
    }
}

internal class ChatTaskPresenceException(cause: Throwable) : Exception(cause)
