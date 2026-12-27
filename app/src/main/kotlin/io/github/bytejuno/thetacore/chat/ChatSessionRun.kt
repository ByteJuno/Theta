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
    val projectInstructions: String = "",
    val projectDirectory: String = "",
    val character: io.github.bytejuno.thetacore.agent.ledger.CharacterChat? = null,
    val model: String? = null,
    val fromWakeup: Boolean = false,
    val modelLabel: String? = null,
) {
    var job: Job? = null
    var stoppedByUser = false
    var goalLoop: GoalContinuation? = null
    var titleSeed: TitleSeed? = null
    var timelineTiming = TimelineTiming(runId, timelineNowMillis())
    val stream = ChatRunStream()
    val turnStartedAtMs: Long = timelineNowMillis()
    val modelTiming = ChatModelTiming(turnStartedAtMs)
    @Volatile var lastModelFailure: ChatFailureDetail? = null

    fun previewText(): String = stream.previewText()
    fun liveReasoningText(): String = stream.liveReasoningText()
    fun presence(fallback: ChatTaskPresence): ChatTaskPresence = scheduled?.presence ?: fallback
    suspend fun prompts(fallback: suspend () -> ChatPromptSnapshot): ChatPromptSnapshot =
        scheduled?.prompts ?: fallback()
}
