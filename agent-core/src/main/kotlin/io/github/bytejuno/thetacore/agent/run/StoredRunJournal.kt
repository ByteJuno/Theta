package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.serialization.Serializable

data class JournalReply(val sequence: Long, val requestId: String, val partial: Message,
    val reason: String, val historyRevision: Long, val usage: TokenUsage? = null)
data class JournalPage(val replies: List<JournalReply>, val older: Long?, val lastInputTokens: Long? = null)

@Serializable
internal data class StoredAttempt(val sequence: Long, val requestId: String, val targetId: String,
    val mode: ModelExecutionMode, val historyRevision: Long, val partial: StoredMessage? = null,
    val finish: FinishReason? = null, val error: ModelErrorCode? = null, val cancelled: Boolean = false,
    val complete: Boolean = false, val usage: List<Long?> = emptyList(), val disposition: String? = null) {
    fun reply(): JournalReply? {
        val reason = when {
            !complete || cancelled || finish == null && error == null -> "INTERRUPTED"
            error != null -> error.name
            finish == FinishReason.REFUSAL || finish == FinishReason.CONTENT_FILTER -> finish.name
            finish in setOf(FinishReason.STOP, FinishReason.OTHER, FinishReason.TOOL_CALLS) &&
                disposition == HistoryDisposition.DISCARD.name -> "EMPTY_RESPONSE"
            finish in setOf(FinishReason.LENGTH, FinishReason.CONTEXT_EXCEEDED) &&
                (disposition == HistoryDisposition.DISCARD.name || disposition == null) -> finish!!.name
            else -> return null
        }
        return JournalReply(sequence, requestId, partial?.let(HistoryCodec::decodeMessage)
            ?: message(Role.ASSISTANT), reason, historyRevision,
            usage.takeIf { it.isNotEmpty() }?.let {
                tokenUsage(it.getOrNull(0), it.getOrNull(1), it.getOrNull(2), it.getOrNull(3), it.getOrNull(4))
            })
    }
}

class StoredRunJournal(private val history: SqliteRunHistory) : RunJournal {
    override fun submitted(requestId: String, targetId: String, mode: ModelExecutionMode) =
        history.journalSubmitted(requestId, targetId, mode)
    override fun finished(attempt: ModelAttempt) = history.journalFinished(attempt)
}

@Serializable
data class ChatTaskContext(val taskChainId: String, val goal: String, val priorMessageCount: Int,
    val summaryWindowTokens: Long? = null, val contextWindowTokens: Long? = summaryWindowTokens)
