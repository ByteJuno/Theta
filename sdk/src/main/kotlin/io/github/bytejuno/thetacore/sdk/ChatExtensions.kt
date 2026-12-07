package io.github.bytejuno.thetacore.sdk

import androidx.compose.runtime.Composable
import io.github.bytejuno.thetacore.sdk.protocol.ContentPart
import io.github.bytejuno.thetacore.sdk.protocol.Message
import io.github.bytejuno.thetacore.sdk.protocol.Role
import kotlinx.coroutines.flow.StateFlow

/**
 * Slash command extension mounted in Theta's chat composer autocomplete (API Level 2).
 * Typing `/<name>` shows suggestions and executes [execute] when selected or submitted.
 */
interface SlashCommand : Extension {
    /** Trigger token without a leading `/` (for example `"summarize"`). */
    val name: String
    val description: String
    val usageHint: String? get() = null

    suspend fun execute(args: String, ctx: SlashCommandContext): SlashCommandResult
}

interface SlashCommandContext {
    val sessionId: String?
    val currentDraft: String
    fun setDraft(text: String)
    fun sendMessage(text: String)
}

sealed interface SlashCommandResult {
    object Handled : SlashCommandResult
    interface ExpandPrompt : SlashCommandResult {
        val prompt: String
        val autoSend: Boolean
    }
    interface Message : SlashCommandResult {
        val text: String
    }

    companion object {
        fun expandPrompt(prompt: String, autoSend: Boolean = false): ExpandPrompt =
            ExpandPromptResultImpl(prompt, autoSend)

        fun message(text: String): Message =
            MessageResultImpl(text)
    }
}

/**
 * Custom Compose renderer for matching chat message parts or tool cards (API Level 2).
 * Higher [priority] renderers are checked first.
 */
interface MessagePartRenderer : Extension {
    val priority: Int get() = 0
    fun matches(part: ChatMessagePartView): Boolean

    @Composable
    fun Render(part: ChatMessagePartView)
}

interface ChatMessagePartView {
    val sessionId: String?
    val role: Role
    val part: ContentPart
    val toolCallId: String?
    val toolName: String?
    val toolArgsJson: String?
    val toolStatus: String?
    val toolOutputText: String?
}

/**
 * Custom quick-action button mounted in Theta's chat composer bar (API Level 2).
 * Higher [priority] actions appear first.
 */
interface ComposerAction : Extension {
    val label: String
    val contentDescription: String get() = label
    val priority: Int get() = 0

    fun isVisible(ctx: ComposerActionContext): Boolean = true

    /** Optional custom icon content; default leaves the host to render a text chip. */
    @Composable
    fun Icon() {}

    fun onClick(ctx: ComposerActionContext)
}

interface ComposerActionContext {
    val sessionId: String?
    val draftText: String
    val isRunning: Boolean
    fun setDraft(text: String)
    fun appendDraft(text: String)
    fun sendMessage(text: String)
    fun openSettings()
    fun openPlugins()
}

/**
 * Full-page replaceable chat surface extension (API Level 2).
 *
 * Higher [priority] surfaces win when multiple plugins register one. In crash-recovery mode
 * (see DESIGN.md §7.1), the host always disables custom [ChatSurface] extensions and falls back
 * to built-in `DefaultChatSurface` so Settings and Plugin Management remain reachable.
 */
interface ChatSurface : Extension {
    val displayName: String
    val priority: Int get() = 0

    @Composable
    fun Content(stateFlow: StateFlow<ChatSurfaceState>, callbacks: ChatSurfaceCallbacks)
}

interface ChatSurfaceModelOption {
    val providerId: String
    val modelId: String
    val label: String
    val providerName: String
}

interface ChatSurfaceState {
    val sessionId: String?
    val sessions: List<SessionSummary>
    val messages: List<Message>
    val streamingText: String
    val isRunning: Boolean
    val isLoading: Boolean
    val activeProviderId: String?
    val activeModelId: String?
    val activeModelLabel: String?
    val availableModels: List<ChatSurfaceModelOption>
    val draftText: String
    val recoveryMode: Boolean
}

interface ChatSurfaceCallbacks {
    fun onDraftChange(text: String)
    fun onSend(text: String? = null)
    fun onStop()
    fun onNewSession()
    fun onSelectSession(sessionId: String)
    fun onSwitchModel(providerId: String, modelId: String)
    fun onOpenSettings()
    fun onOpenPlugins()
    fun onOpenSessions() {}
}

private class ExpandPromptResultImpl(
    override val prompt: String,
    override val autoSend: Boolean,
) : SlashCommandResult.ExpandPrompt

private class MessageResultImpl(
    override val text: String,
) : SlashCommandResult.Message
