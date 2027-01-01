package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.plugin.PluginRestorePolicy
import io.github.bytejuno.thetacore.plugin.SdkProtocolBridge
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.sdk.ChatMessagePartView
import io.github.bytejuno.thetacore.sdk.ChatSurface
import io.github.bytejuno.thetacore.sdk.ChatSurfaceCallbacks
import io.github.bytejuno.thetacore.sdk.ChatSurfaceModelOption
import io.github.bytejuno.thetacore.sdk.ChatSurfaceState
import io.github.bytejuno.thetacore.plugin.BoundComposerAction
import io.github.bytejuno.thetacore.sdk.ComposerActionContext
import io.github.bytejuno.thetacore.sdk.MessagePartRenderer
import io.github.bytejuno.thetacore.sdk.protocol.Role as SdkRole
import io.github.bytejuno.thetacore.sdk.SlashCommand
import io.github.bytejuno.thetacore.sdk.SlashCommandContext
import io.github.bytejuno.thetacore.sdk.SlashCommandResult
import io.github.bytejuno.thetacore.sdk.sessionSummary

internal data class SlashCommandInvocation(
    val command: SlashCommand,
    val args: String,
)

/** Filters registered slash commands for composer autocomplete when the draft starts with `/`. */
internal fun matchSlashSuggestions(draft: String, commands: List<SlashCommand>): List<SlashCommand> {
    if (commands.isEmpty() || !draft.startsWith("/") || '\n' in draft) return emptyList()
    val body = draft.substring(1)
    val spaceIndex = body.indexOf(' ')
    val query = (if (spaceIndex >= 0) body.substring(0, spaceIndex) else body).trim()
    val filtered = if (spaceIndex >= 0) {
        commands.filter { it.name.equals(query, ignoreCase = true) }
    } else if (query.isEmpty()) {
        commands
    } else {
        commands.filter { it.name.startsWith(query, ignoreCase = true) }
    }
    return filtered.sortedBy { it.name.lowercase() }
}

/** Parses a submitted composer draft into a matching [SlashCommandInvocation], or null for normal chat. */
internal fun parseSlashInvocation(draft: String, commands: List<SlashCommand>): SlashCommandInvocation? {
    val trimmed = draft.trim()
    if ((!trimmed.startsWith("/") && !trimmed.startsWith("／")) || commands.isEmpty()) return null
    val body = trimmed.substring(1)
    if (body.isEmpty()) return null
    val splitIndex = body.indexOfFirst { it.isWhitespace() }
    val name = if (splitIndex < 0) body else body.substring(0, splitIndex)
    val args = if (splitIndex < 0) "" else body.substring(splitIndex).trim()
    val matched = commands.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
    return SlashCommandInvocation(matched, args)
}

internal fun buildSlashDraftText(command: SlashCommand): String = "/${command.name} "

internal fun ChatComposerDraft.matchesSlashInvocation(session: String, selected: String?, version: String) =
    session == selected && textVersion == version

internal fun completeSlashCommand(outcome: SlashCommandResult,
    current: () -> Boolean, edit: (String) -> Unit, send: (String) -> Unit, notice: (String) -> Unit) {
    if (!current()) return
    when (outcome) {
        SlashCommandResult.Handled -> edit("")
        is SlashCommandResult.Message -> { notice(outcome.text); edit("") }
        is SlashCommandResult.ExpandPrompt -> {
            edit(outcome.prompt)
            if (outcome.autoSend && outcome.prompt.isNotBlank()) send(outcome.prompt)
        }
    }
}

internal fun createSlashCommandContext(
    sessionId: String?,
    currentDraft: String,
    setDraft: (String) -> Unit,
    sendMessage: (String) -> Unit,
): SlashCommandContext = object : SlashCommandContext {
    override val sessionId: String? = sessionId
    override val currentDraft: String = currentDraft
    override fun setDraft(text: String) = setDraft(text)
    override fun sendMessage(text: String) = sendMessage(text)
}

internal fun buildChatMessagePartView(
    sessionId: String?,
    author: Role,
    part: ContentPart,
    record: InvocationRecord?,
): ChatMessagePartView {
    val sdkPart = SdkProtocolBridge.toSdkContentPart(part)
    val toolCall = part as? ContentPart.ToolCall
    return object : ChatMessagePartView {
        override val sessionId: String? = sessionId
        override val role: SdkRole = SdkRole.valueOf(author.name)
        override val part = sdkPart
        override val toolCallId: String? = toolCall?.binding?.callId
        override val toolName: String? = toolCall?.name
        override val toolArgsJson: String? = toolCall?.argsJson
        override val toolStatus: String? = record?.state?.name
        override val toolOutputText: String? = record?.result?.text
    }
}

internal data class MatchedChatPart(val renderer: MessagePartRenderer, val view: ChatMessagePartView)

internal fun findMatchingPartRenderer(
    renderers: List<MessagePartRenderer>,
    view: ChatMessagePartView,
): MessagePartRenderer? {
    if (renderers.isEmpty()) return null
    val ordered = renderers.sortedByDescending { it.priority }
    return ordered.firstOrNull { renderer ->
        runCatching { renderer.matches(view) }.getOrDefault(false)
    }
}

internal fun buildComposerActionContext(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
): ComposerActionContext = object : ComposerActionContext {
    override val sessionId: String? = snapshot.chat.sessionId
    override val draftText: String = snapshot.draft.text
    override val isRunning: Boolean = snapshot.chat.active || snapshot.chat.pending
    override fun setDraft(text: String) = actions.edit(text)
    override fun appendDraft(text: String) {
        val current = snapshot.draft.text
        val next = if (current.isEmpty()) text else "$current$text"
        actions.edit(next)
    }
    override fun sendMessage(text: String) = actions.sendDirectText(text)
    override fun openSettings() = actions.settings()
    override fun openPlugins() = actions.plugins()
}

internal fun visibleComposerActions(
    composerActions: List<BoundComposerAction>,
    ctx: ComposerActionContext,
): List<BoundComposerAction> =
    composerActions
        .sortedByDescending { it.action.priority }
        .filter { bound -> runCatching { bound.action.isVisible(ctx) }.getOrDefault(false) }

/**
 * Selects the highest-priority custom [ChatSurface], or returns `null` (falling back to
 * `DefaultChatSurface`) whenever crash-recovery / safe mode is active (DESIGN.md §7.1).
 */
internal fun resolveActiveChatSurface(
    surfaces: List<Pair<String, ChatSurface>>,
    recoveryPolicy: PluginRestorePolicy?,
    safeMode: Boolean,
): Pair<String, ChatSurface>? {
    if (safeMode || recoveryPolicy?.skipCode == true) return null
    return surfaces
        .sortedWith(compareByDescending<Pair<String, ChatSurface>> { it.second.priority }.thenBy { it.first }.thenBy { it.second.id })
        .firstOrNull()
}

internal fun buildChatSurfaceState(
    snapshot: ChatUiSnapshot,
    recoveryMode: Boolean,
): ChatSurfaceState {
    val activeRef = snapshot.models.catalog.bindings.activeChatModelRef
    val activeModel = snapshot.models.catalog.model(activeRef)
    val options = snapshot.models.catalog.providers.flatMap { configured ->
        configured.models.filter { it.chat }.map { model ->
            object : ChatSurfaceModelOption {
                override val providerId: String = configured.connection.providerId
                override val modelId: String = model.modelId
                override val label: String = model.label
                override val providerName: String = configured.connection.displayName
            }
        }
    }
    val sdkMessages = snapshot.chat.messages.map { SdkProtocolBridge.toSdkMessage(it) }
    val sdkSessions = snapshot.chat.sessions.map { preview ->
        sessionSummary(preview.sessionId, preview.title, 0L)
    }
    return object : ChatSurfaceState {
        override val sessionId: String? = snapshot.chat.sessionId
        override val sessions = sdkSessions
        override val messages = sdkMessages
        override val streamingText: String = snapshot.stream
        override val isRunning: Boolean = snapshot.chat.active || snapshot.chat.pending
        override val isLoading: Boolean = snapshot.chat.loading
        override val activeProviderId: String? = activeRef?.providerId
        override val activeModelId: String? = activeRef?.modelId
        override val activeModelLabel: String? = activeModel?.label
        override val availableModels: List<ChatSurfaceModelOption> = options
        override val draftText: String = snapshot.draft.text
        override val recoveryMode: Boolean = recoveryMode
    }
}

internal fun buildChatSurfaceCallbacks(
    actions: ChatUiActions,
    onOpenSessions: () -> Unit = {},
): ChatSurfaceCallbacks = object : ChatSurfaceCallbacks {
    override fun onDraftChange(text: String) = actions.edit(text)
    override fun onSend(text: String?) {
        if (text != null) actions.sendDirectText(text) else actions.send()
    }
    override fun onStop() = actions.stop()
    override fun onNewSession() = actions.newSession()
    override fun onSelectSession(sessionId: String) = actions.selectSession(sessionId)
    override fun onSwitchModel(providerId: String, modelId: String) =
        actions.selectModel(ModelRef(providerId, modelId))
    override fun onOpenSettings() = actions.settings()
    override fun onOpenPlugins() = actions.plugins()
    override fun onOpenSessions() = onOpenSessions()
}
