package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import kotlinx.coroutines.Job

/**
 * Resources owned by one admitted run, independent of the selected UI session.
 * Job, history and timing mutations remain serialized by ChatSessionOwner's gate.
 * Stream reads/writes synchronize internally because model callbacks and UI reads race.
 * The owner retains responsibility for history hand-off and durable finalization.
 */
internal class ChatSessionRun(
    val sessionId: String,
    val history: SqliteRunHistory,
    val runId: String,
    val executionId: String,
    val scheduled: ScheduledChatContext? = null,
    val interactive: Boolean = false,
) {
    var job: Job? = null
    var timelineTiming = TimelineTiming(runId, timelineNowMillis())
    val stream = ChatRunStream()
    val turnStartedAtMs: Long = timelineNowMillis()
    @Volatile var requestStartedAtMs: Long = turnStartedAtMs
    @Volatile var firstTokenAtMs: Long? = null
    val turnOutputTokens = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile var lastModelFailure: ChatFailureDetail? = null

    fun previewText(): String = stream.previewText()
    fun liveReasoningText(): String = stream.liveReasoningText()
    fun presence(fallback: ChatTaskPresence): ChatTaskPresence = scheduled?.presence ?: fallback
    suspend fun prompts(fallback: suspend () -> ChatPromptSnapshot): ChatPromptSnapshot =
        scheduled?.prompts ?: fallback()
}
