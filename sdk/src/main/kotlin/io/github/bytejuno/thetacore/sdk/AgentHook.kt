package io.github.bytejuno.thetacore.sdk

import io.github.bytejuno.thetacore.sdk.protocol.ChatRequest
import io.github.bytejuno.thetacore.sdk.protocol.Message
import io.github.bytejuno.thetacore.sdk.protocol.ModelTool
import io.github.bytejuno.thetacore.sdk.protocol.ToolChoice
import io.github.bytejuno.thetacore.sdk.protocol.immutableCopy
import kotlinx.serialization.json.JsonObject

/**
 * Full-pipeline read/write interceptor for agent runs (API Level 2).
 *
 * Hooks are ordered by descending [priority] (higher priority executes first), with deterministic
 * tie-breaking by plugin ID and extension ID. All methods have default pass-through implementations.
 * In crash-recovery mode, custom [AgentHook] extensions are automatically disabled by the host.
 */
interface AgentHook : Extension {
    val priority: Int get() = 0

    /** Inspect or rewrite the outgoing [ChatRequest] before submission to the model provider. */
    suspend fun beforeModelRequest(ctx: ModelRequestHookContext): ModelRequestPatch? = null

    /** Intercept a tool call before execution to proceed, rewrite arguments, or short-circuit. */
    suspend fun beforeToolCall(ctx: ToolCallHookContext): ToolCallDecision = ToolCallDecision.Proceed

    /** Inspect or rewrite a tool's [ToolResult] after execution before recording it to the ledger. */
    suspend fun afterToolCall(ctx: ToolResultHookContext): ToolResult? = null

    /**
     * Take over long-conversation context compaction/summarization.
     * Returning a non-blank string replaces the kernel summarizer; returning `null` falls through
     * to the next hook and ultimately to the kernel default chunked compaction.
     */
    suspend fun onCompactContext(ctx: ContextCompactionHookContext): String? = null
}

interface ModelRequestHookContext {
    val runId: String
    val sessionId: String
    val step: Int
    val request: ChatRequest
}

interface ModelRequestPatch {
    val hasSystem: Boolean
    val system: String?
    val messages: List<Message>?
    val tools: List<ModelTool>?
    val toolChoice: ToolChoice?
    val hasReasoningLevel: Boolean
    val reasoningLevel: String?
    val hasMaxOutputTokens: Boolean
    val maxOutputTokens: Int?
    val hasTemperature: Boolean
    val temperature: Double?
    val hasTopP: Boolean
    val topP: Double?
    val stopSequences: List<String>?
    val extraBody: JsonObject?
}

class ModelRequestPatchBuilder {
    private var _hasSystem = false
    private var _system: String? = null
    private var _hasReasoningLevel = false
    private var _reasoningLevel: String? = null
    private var _hasMaxOutputTokens = false
    private var _maxOutputTokens: Int? = null
    private var _hasTemperature = false
    private var _temperature: Double? = null
    private var _hasTopP = false
    private var _topP: Double? = null

    var system: String?
        get() = _system
        set(value) {
            _hasSystem = true
            _system = value
        }

    var messages: List<Message>? = null
    var tools: List<ModelTool>? = null
    var toolChoice: ToolChoice? = null

    var reasoningLevel: String?
        get() = _reasoningLevel
        set(value) {
            _hasReasoningLevel = true
            _reasoningLevel = value
        }

    var maxOutputTokens: Int?
        get() = _maxOutputTokens
        set(value) {
            _hasMaxOutputTokens = true
            _maxOutputTokens = value
        }

    var temperature: Double?
        get() = _temperature
        set(value) {
            _hasTemperature = true
            _temperature = value
        }

    var topP: Double?
        get() = _topP
        set(value) {
            _hasTopP = true
            _topP = value
        }

    var stopSequences: List<String>? = null
    var extraBody: JsonObject? = null

    fun build(): ModelRequestPatch = ModelRequestPatchImpl(
        hasSystem = _hasSystem,
        system = _system,
        messages = messages?.let(::immutableCopy),
        tools = tools?.let(::immutableCopy),
        toolChoice = toolChoice,
        hasReasoningLevel = _hasReasoningLevel,
        reasoningLevel = _reasoningLevel,
        hasMaxOutputTokens = _hasMaxOutputTokens,
        maxOutputTokens = _maxOutputTokens,
        hasTemperature = _hasTemperature,
        temperature = _temperature,
        hasTopP = _hasTopP,
        topP = _topP,
        stopSequences = stopSequences?.let(::immutableCopy),
        extraBody = extraBody,
    )
}

fun modelRequestPatch(configure: ModelRequestPatchBuilder.() -> Unit): ModelRequestPatch =
    ModelRequestPatchBuilder().apply(configure).build()

interface ToolCallHookContext {
    val runId: String
    val sessionId: String
    val callId: String
    val toolKey: String
    val modelToolName: String
    val args: JsonObject
}

sealed interface ToolCallDecision {
    object Proceed : ToolCallDecision
    interface RewriteArgs : ToolCallDecision { val args: JsonObject }
    interface ShortCircuit : ToolCallDecision { val result: ToolResult }

    companion object {
        fun rewriteArgs(args: JsonObject): RewriteArgs = RewriteArgsDecisionImpl(args)
        fun shortCircuit(result: ToolResult): ShortCircuit = ShortCircuitDecisionImpl(result)
    }
}

interface ToolResultHookContext {
    val runId: String
    val sessionId: String
    val callId: String
    val toolKey: String
    val modelToolName: String
    val args: JsonObject
    val result: ToolResult
}

interface ContextCompactionHookContext {
    val runId: String
    val sessionId: String
    val reference: String
    val goal: String
    val messages: List<Message>
    val contextWindowTokens: Long?
}

private class ModelRequestPatchImpl(
    override val hasSystem: Boolean,
    override val system: String?,
    override val messages: List<Message>?,
    override val tools: List<ModelTool>?,
    override val toolChoice: ToolChoice?,
    override val hasReasoningLevel: Boolean,
    override val reasoningLevel: String?,
    override val hasMaxOutputTokens: Boolean,
    override val maxOutputTokens: Int?,
    override val hasTemperature: Boolean,
    override val temperature: Double?,
    override val hasTopP: Boolean,
    override val topP: Double?,
    override val stopSequences: List<String>?,
    override val extraBody: JsonObject?,
) : ModelRequestPatch

private class RewriteArgsDecisionImpl(override val args: JsonObject) : ToolCallDecision.RewriteArgs
private class ShortCircuitDecisionImpl(override val result: ToolResult) : ToolCallDecision.ShortCircuit
