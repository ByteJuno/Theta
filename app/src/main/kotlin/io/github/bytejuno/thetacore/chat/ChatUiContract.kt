package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.ContextSummary
import io.github.bytejuno.thetacore.agent.run.HistoryMatch
import io.github.bytejuno.thetacore.agent.run.HistoryMatches
import io.github.bytejuno.thetacore.agent.run.RequestUsagePage
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.plugin.BoundComposerAction
import io.github.bytejuno.thetacore.sdk.ExternalSessionGroup
import io.github.bytejuno.thetacore.sdk.MessagePartRenderer
import io.github.bytejuno.thetacore.sdk.SlashCommand
import kotlinx.serialization.json.JsonObject

/** App-only read projection. No owner, store or mutable draft is exposed to the surface. */
internal data class ChatUiSnapshot(
    val chat: ChatState,
    val models: ModelSelectionState,
    val approval: ChatApprovalSettings,
    val persona: ChatPersonaState,
    val stream: String,
    val draft: ChatDraftSnapshot,
    val enabledPlugins: Int,
    val externalSessionGroups: List<ExternalSessionGroup> = emptyList(),
    val slashCommands: List<SlashCommand> = emptyList(),
    val messagePartRenderers: List<MessagePartRenderer> = emptyList(),
    val composerActions: List<BoundComposerAction> = emptyList(),
    val recoveryMode: Boolean = false,
    val pluginNotice: String? = null,
    val liveReasoning: String = "",
)
internal data class ChatDraftSnapshot(val text: String, val images: List<PendingUserImage>, val error: Int?,
    val documents: List<ComposerDocument> = emptyList(), val importing: Boolean = false)
internal data class ChatUiActions(
    val newSession: () -> Unit,
    val selectSession: (String) -> Unit,
    val deleteSession: (String) -> Unit,
    val moreSessions: () -> Unit,
    val older: () -> Unit,
    val latest: () -> Unit,
    val olderReplies: () -> Unit,
    val continueSavedStep: () -> Unit,
    val edit: (String) -> Unit,
    val removeImage: (String) -> Unit,
    val gallery: () -> Unit,
    val camera: () -> Unit,
    val send: () -> Unit,
    val stop: () -> Unit,
    val plugins: () -> Unit,
    val settings: () -> Unit,
    val providers: () -> Unit,
    val selectModel: (ModelRef) -> Unit,
    val selectPersona: (String?) -> Unit,
    val reloadPersona: () -> Unit,
    val decide: (String, String, Decision) -> Unit,
    val resolve: (String, String, RecoveryResolution) -> Unit,
    val recover: (ChatRecoveryToken, ChatRecoveryAction, Long?, Boolean) -> Unit,
    val input: (String, String, JsonObject?) -> Unit,
    val userImage: suspend (String, String) -> ByteArray?,
    val generatedImage: suspend (String, String) -> ByteArray?,
    val queue: (Boolean) -> Unit = {},
    val cancelQueue: () -> Unit = {},
    val sendQueue: () -> Unit = {},
    val fork: (ChatForkPoint, String?) -> Unit = { _, _ -> },
    val files: () -> Unit = {},
    val removeDocument: (String) -> Unit = {},
    val renameSession: (String, String?) -> Unit = { _, _ -> },
    val pinSession: (String, Boolean) -> Unit = { _, _ -> },
    val exportSession: (String) -> Unit = {},
    val searchSessions: (String) -> Unit = {},
    val appendSpeech: (String) -> Unit = {},
    val devicePermissions: () -> Unit = {},
    val personas: () -> Unit = {},
    val characters: (() -> Unit)? = null,
    val saveStory: (suspend (String, CharacterChat, String, String, String) -> Boolean)? = null,
    val openExternalSession: (ExternalSessionGroup, String) -> Unit = { _, _ -> },
    val selectGroup: (SessionGroupFilter) -> Unit = {},
    val createGroup: (String, Set<String>) -> Unit = { _, _ -> },
    val renameGroup: (String, String) -> Unit = { _, _ -> },
    val deleteGroup: (String) -> Unit = {},
    val assignSessionGroup: (Set<String>, String?) -> Unit = { _, _ -> },
    val saveProject: SaveProject? = null,
    val openProjectFiles: ((SessionGroup) -> Unit)? = null,
    val openProjectTerminal: ((SessionGroup) -> Unit)? = null,
    val runSlashCommand: (SlashCommand, String) -> Unit = { _, _ -> },
    val sendDirectText: (String) -> Unit = {},
    val dismissPluginNotice: () -> Unit = {},
    val steerQueue: () -> Unit = {},
    val recallQueue: (() -> Unit)? = null,
    val compactContext: () -> Unit = {},
    val readUsage: (suspend (String, Long) -> RequestUsagePage)? = null,
    val readSummary: (suspend (String) -> ContextSummary?)? = null,
    val selectReasoningLevel: (String?) -> Unit = {},
    val automation: () -> Unit = {},
    val workspace: () -> Unit = {},
    val memory: () -> Unit = {},
    val sendSuggestion: (String) -> Unit = {},
    val attachFromHistory: ((suspend () -> ByteArray?) -> Unit)? = null,
    val generatedGallery: (() -> Unit)? = null,
    val reviseQueue: ((QueueRevision, (Boolean) -> Unit) -> Unit)? = null,
    val recallEntry: ((ComposerFollowUp, (Boolean) -> Unit) -> Unit)? = null,
    val appendQueueEdit: ((String) -> Boolean)? = null,
    val pauseQueue: (() -> Unit)? = null,
    val resumeQueue: (() -> Unit)? = null,
    val readWebResult: (suspend (String, String) -> JsonObject?)? = null,
    val subagentReports: SubagentReports? = null,
    val searchHistory: (suspend (String, Long, String) -> HistoryMatches)? = null,
    val readMatch: (suspend (HistoryMatch) -> ChatState)? = null,
)
