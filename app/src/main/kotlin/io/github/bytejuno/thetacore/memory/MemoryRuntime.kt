package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.InvocationStore
import io.github.bytejuno.thetacore.agent.memory.MemoryPrompt
import io.github.bytejuno.thetacore.chat.ChatPromptSnapshot
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val interactiveMemoryKeys = setOf(MEMORY_FORGET_KEY, RESEARCH_READ, RESEARCH_WRITE, FOCUS_READ, FOCUS_UPDATE)

internal fun memoryTools(context: android.content.Context, store: InvocationStore): List<io.github.bytejuno.thetacore.sdk.Tool> {
    val agent = store as? AndroidAgentStore ?: return emptyList()
    val memories = agent.memories
    val host = context.applicationContext as? ThetaApplication
    val notices = host?.memoryNotices
    val interactive = host?.let { app ->
        suspend fun allowed(env: io.github.bytejuno.thetacore.sdk.ToolEnv, key: String): Boolean {
            val ticket = app.hostTools().ledger.get(env.callId)
            return ticket?.state == io.github.bytejuno.thetacore.agent.ledger.Status.RUNNING &&
                ticket.input.definition?.builtinToolKey == key && !ticket.input.unattended &&
                ticket.input.runId == env.runId && ticket.input.sessionId == env.sessionId &&
                memories.enabled() && agent.sessionMetadata.characters.forSession(env.sessionId) == null
        }
        val forget = MemoryForgetTool(RelatedRecords(memories, app.briefings, app.memoryNotices) { app.scheduleBriefings() },
            app.forgetReviews, context.getString(R.string.focus_forget_preview)) { allowed(it, MEMORY_FORGET_KEY) }
        listOf(forget, ResearchTool(false, app.briefings, allowed = ::allowed),
            ResearchTool(true, app.briefings,
                exportToWorkspace = { note -> note.exportCopy(WorkspaceManager.get(context).rootDir) },
                allowed = ::allowed),
            FocusReadTool(app.briefings) { allowed(it, FOCUS_READ) },
            FocusUpdateTool(app.briefings, app.focusReviews, context.getString(R.string.focus_review),
                { allowed(it, FOCUS_UPDATE) }, { app.scheduleBriefings() }))
    }.orEmpty()
    return listOf("memory_search", "memory_save", "memory_update", "memory_block_update", "memory_delete").map { id ->
        MemoryTool(id, memories, notices) { context.getString(memoryErrorResource(it)) }
    } + interactive + listOf(false, true).map { io.github.bytejuno.thetacore.chat.CharacterMemoryTool(agent.sessionMetadata.characters, it) }
}

internal fun memoryErrorResource(error: MemoryError): Int = when (error) {
    MemoryError.INPUT -> R.string.memory_input_error
    MemoryError.CAPACITY -> R.string.memory_capacity_error
    MemoryError.DISABLED -> R.string.memory_disabled_error
    MemoryError.STORAGE -> R.string.memory_storage_error
}

internal suspend fun memoryPromptSnapshot(host: ThetaApplication, queryHint: String? = null): ChatPromptSnapshot = withContext(Dispatchers.IO) {
    val store = requireNotNull(host.hostTools().sessionStore).memories
    val base = host.personaSettings.resolve(host.plugins.activePromptData())
    val snapshot = store.promptSnapshot(queryHint)
    host.recordMemoryAccess(store, snapshot.entryIds)
    base.copy(memorySection = snapshot.section)
}

internal fun systemWithMemory(prompts: ChatPromptSnapshot, base: String?, reader: String?): String? =
    MemoryPrompt.append(prompts.data.system(base, prompts.persona, reader), prompts.memorySection)

internal object MemoryUiKeys {
    const val GENERAL = "general"
    const val CONTENT = "memory-content"
    const val CATEGORY = "memory-category"
    const val ENABLED = "memory-enabled"
    const val SEARCH = "memory-search"
    const val FEEDBACK = "memory-feedback"
    const val ENTRY = "memory-entry"
    const val AUTO_EXTRACT = "memory-auto-extract"
    const val BLOCK_PREFIX = "memory-block-"
    const val BLOCK_CONTENT = "memory-block-content"
    const val PREVIEW_QUERY = "memory-preview-query"
    const val PREVIEW_RESULT = "memory-preview-result"
    const val MAINTENANCE_FEEDBACK = "memory-maintenance-feedback"
    const val NOTICE = "memory-notice"
    const val USER_PROFILE = "user_profile"
    const val PREFERENCES = "preferences"
    const val PROPOSALS_LINK = "memory-proposals-link"
    const val APPROVAL_SWITCH = "memory-approval-switch"
    const val PROPOSAL_APPROVE = "proposal-approve"
    const val PROPOSAL_REJECT = "proposal-reject"
    const val PROPOSAL_EDIT_INPUT = "proposal-edit-input"
    const val SKILL_IMPORT_INPUT = "skill-import-input"
    const val SKILL_IMPORT_FETCH = "skill-import-fetch"
    const val SKILL_IMPORT_INSTALL = "skill-import-install"
}
