package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R

internal enum class ComposerCommand(val id: String, val label: Int) {
    GOAL("goal", R.string.command_goal),
    MODEL("model", R.string.chat_session_model_title),
    STATUS("status", R.string.chat_context_usage_title),
    COMPACT("compact", R.string.chat_context_compact_action),
    SKILLS("skills", R.string.skills_title),
    TERMINAL("terminal", R.string.inspector_terminal),
    BROWSER("browser", R.string.browser_stage_title),
    EXPORT("export", R.string.session_export),
    NEW("new", R.string.chat_new),
    MEMORY("memory", R.string.memory_title),
    SETTINGS("settings", R.string.chat_settings),
    STOP("stop", R.string.chat_stop),
}

internal data class CommandInput(val query: String, val args: String, val separated: Boolean) {
    val name: ComposerCommand? get() = ComposerCommand.entries.firstOrNull { it.id.equals(query, true) }
}

/** Only leading commands. Leave paths, Markdown, code, // comments and URLs alone. */
internal fun parseComposerCommand(text: String): CommandInput? {
    val raw = text.trimStart()
    if (!raw.startsWith('/') && !raw.startsWith('／')) return null
    val token = raw.drop(1).takeWhile { !it.isWhitespace() }
    if (token.length > 128 || token.any { !it.isLetterOrDigit() && it !in "_-." }) return null
    val tail = raw.drop(token.length + 1)
    if (token.isEmpty() && tail.isNotEmpty()) return null
    return CommandInput(token, tail.trim(), tail.isNotEmpty())
}

internal fun ComposerCommand.available(snapshot: ChatUiSnapshot, actions: ChatUiActions, hasModelPicker: Boolean): Boolean {
    val state = snapshot.chat
    if (state.loading || state.sessionId == null || state.archivedTask != null || snapshot.draft.importing) return false
    val idle = !state.active && !state.pending && !state.compacting && state.toolInputs.isEmpty()
    return when (this) {
        ComposerCommand.GOAL -> actions.saveGoal != null && state.character == null &&
            ((idle && !state.goalNeedsRecovery()) || state.chatGoal != null)
        ComposerCommand.MODEL -> idle && state.recovery == null && hasModelPicker && !snapshot.models.loading
        ComposerCommand.COMPACT -> idle && state.recovery == null && state.canCompactContext
        ComposerCommand.SKILLS -> actions.openSkills != null && !snapshot.recoveryMode
        ComposerCommand.TERMINAL -> actions.openTerminal != null
        ComposerCommand.BROWSER -> actions.openBrowser != null && !snapshot.recoveryMode
        ComposerCommand.EXPORT -> state.messages.isNotEmpty()
        ComposerCommand.STOP -> state.active && state.executionId != null
        else -> true
    }
}
