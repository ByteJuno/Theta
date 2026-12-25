package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.serialization.Serializable

data class JournalReply(val sequence: Long, val requestId: String, val partial: Message,
    val reason: String, val historyRevision: Long, val usage: TokenUsage? = null)
data class JournalPage(val replies: List<JournalReply>, val older: Long?, val lastInputTokens: Long? = null,
    val requests: RequestUsagePage = RequestUsagePage())

/** Most recent first. Auxiliary or discarded requests may cost tokens, but cannot define the chat context. */
data class RequestUsagePage(val items: List<RequestUsage> = emptyList(), val older: Long? = null)
data class RequestUsage(val sequence: Long, val kept: Boolean, val usage: TokenUsage?)

data class ContextSummary(val text: String, val coveredMessages: Int, val remainingMessages: Int,
    val beforeEstimatedTokens: Long? = null, val afterEstimatedTokens: Long? = null)

@Serializable
internal data class CompactionEstimates(val viewId: String, val before: Long?, val after: Long?)

@Serializable
enum class CompactionStatus { RUNNING, SUCCEEDED, FAILED }

@Serializable
data class CompactionStatusRecord(
    val status: CompactionStatus,
    val reason: String? = null,
    val timestampMs: Long = 0L,
    val beforeEstimatedTokens: Long? = null,
    val afterEstimatedTokens: Long? = null,
    val summarizedMessages: Int = 0,
)

@Serializable
internal data class StoredAttempt(val sequence: Long, val requestId: String, val targetId: String,
    val mode: ModelExecutionMode, val historyRevision: Long, val partial: StoredMessage? = null,
    val finish: FinishReason? = null, val error: ModelErrorCode? = null, val cancelled: Boolean = false,
    val complete: Boolean = false, val usage: List<Long?> = emptyList(), val disposition: String? = null,
    val archiveDeleted: Boolean = false) {
    fun tokenCounts(): TokenUsage? = usage.takeIf { values -> values.any { it != null } }?.let {
        tokenUsage(it.getOrNull(0), it.getOrNull(1), it.getOrNull(2), it.getOrNull(3), it.getOrNull(4))
    }

    fun reply(): JournalReply? {
        if (archiveDeleted) return null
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
            ?: message(Role.ASSISTANT), reason, historyRevision, tokenCounts())
    }
}

class StoredRunJournal(private val history: SqliteRunHistory) : RunJournal {
    override fun submitted(requestId: String, targetId: String, mode: ModelExecutionMode) =
        history.journalSubmitted(requestId, targetId, mode)
    override fun finished(attempt: ModelAttempt) = history.journalFinished(attempt)
}

/** A quick-window turn keeps only its provider/model identity and effort, never connection data. */
@Serializable
data class ChatModelRoute(val providerId: String, val modelId: String, val reasoning: String?) {
    init {
        require(providerId.isNotBlank() && providerId.length <= 256)
        require(modelId.isNotBlank() && modelId.length <= 256)
        require(reasoning == null || reasoning.matches(Regex("[A-Za-z0-9_-]{1,64}")))
    }
}

@Serializable
data class ChatTaskContext(val taskChainId: String, val goal: String, val priorMessageCount: Int,
    val summaryWindowTokens: Long? = null, val contextWindowTokens: Long? = summaryWindowTokens,
    val modelRoute: ChatModelRoute? = null)
