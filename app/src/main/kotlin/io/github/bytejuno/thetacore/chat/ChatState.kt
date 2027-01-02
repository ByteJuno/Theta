package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.PluginToolProgress
import io.github.bytejuno.thetacore.plugin.ToolInputRequest

/** Immutable UI projection. Runtime ownership and stream buffers live outside this snapshot. */
internal data class ChatState(
    val queued: QueuedChatMessage? = null,
    val forkBlocked: Boolean = false,
    val historyRevision: Long = 0,
    val messageOffset: Long = 0,
    val acceptedMessages: Long = 0,
    val acceptedDraft: ChatDraftReceipt? = null,
    val draftSync: Long = 0,
    val loading: Boolean = true,
    val sessions: List<SessionPreview> = emptyList(),
    val taskChannels: List<TaskChannelPreview> = emptyList(),
    val archivedTask: TaskArchiveItem? = null,
    val moreSessionsAvailable: Boolean = false,
    val sessionId: String? = null,
    val messages: List<Message> = emptyList(),
    val replyModels: Map<Long, String> = emptyMap(),
    val messageTimes: Map<Long, Long> = emptyMap(),
    val streamingModel: String? = null,
    val records: Map<String, InvocationRecord> = emptyMap(),
    val toolProgress: Map<String, PluginToolProgress> = emptyMap(),
    val toolInputs: Map<String, ToolInputRequest> = emptyMap(),
    val recoveries: Map<String, RecoveryRequest> = emptyMap(),
    val scheduledRecoveries: List<ScheduledToolRecovery> = emptyList(),
    val older: HistoryCursor? = null,
    val showingOlder: Boolean = false,
    val loadingOlder: Boolean = false,
    val active: Boolean = false,
    val pending: Boolean = false,
    val pendingUnattended: Boolean = false,
    val draft: String = "",
    val notice: Int? = null,
    val error: Int? = null,
    val lastInputTokens: Long? = null,
    val journal: List<JournalReply> = emptyList(),
    val olderJournal: Long? = null,
    val checkpoint: CheckpointInfo? = null,
    val checkpointSettingsChanged: Boolean = false,
    val reconciliation: RetryReconciliation? = null,
    val result: RunResult? = null,
    val summaryWindowTokens: Long? = null,
    val executionId: String? = null,
    val completedSpeechExecution: String? = null,
    // Set only on the final presentation snapshot. Never persisted or replayed on restore.
    val returnFromMainScreen: Boolean = false,
    val contextWindowTokens: Long? = null,
    val recovery: ChatRecoveryToken? = null,
    val personaUnavailable: Boolean = false,
    val personaRecovered: Boolean = false,
    val reasoningAdjustment: io.github.bytejuno.thetacore.agent.provider.openai.ReasoningLevelAdjustment? = null,
    val groups: List<SessionGroup> = emptyList(),
    val currentGroup: SessionGroup? = null,
    val character: CharacterChat? = null,
    val characterPortrait: ByteArray? = null,
    val selectedGroup: SessionGroupFilter = SessionGroupFilter.All,
    val activeSessionIds: Set<String> = emptySet(),
    // Display only. Observers do not own a model execution or block sending another message.
    val monitoringSessionIds: Set<String> = emptySet(),
    val monitorSessions: Map<String, String> = emptyMap(),
    val activeExecutionIds: Map<String, String> = emptyMap(),
    val timelineTiming: TimelineTiming? = null,
    val failureDetail: ChatFailureDetail? = null,
    val usageStats: ChatUsageStats = ChatUsageStats(),
    val requests: RequestUsagePage = RequestUsagePage(),
    val compacting: Boolean = false,
    val compactionStatus: CompactionStatusRecord? = null,
    val followUps: List<ComposerFollowUp> = emptyList(),
    val pendingWakeups: List<SessionWakeupSummary> = emptyList(),
    val taskTrail: List<TaskCheckpoint> = emptyList(),
    val wakeupLimitReached: Boolean = false,
    val sessionUsage: io.github.bytejuno.thetacore.usage.SessionUsageRecord? = null,
    val chatGoal: ChatGoal? = null,
    val agentPlan: AgentPlan? = null,
    val goalRound: Int? = null,
    val interruptedGoal: GoalCheckpoint? = null,
    val goalCanResume: Boolean = false,
    // The drawer can be filtered to a different group while this conversation remains open.
    val selectedPreview: SessionPreview? = null,
) {
    val conversationTitle: String? get() = (selectedPreview?.takeIf { it.sessionId == sessionId }
        ?: sessions.firstOrNull { it.sessionId == sessionId })?.title?.takeIf { it.isNotBlank() }
    fun replyModel(index: Int) = if (index in messages.indices) replyModels[messageOffset + index] else null
}
