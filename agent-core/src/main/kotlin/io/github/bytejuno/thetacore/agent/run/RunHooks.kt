package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.Effect
import io.github.bytejuno.thetacore.agent.protocol.ChatRequest
import io.github.bytejuno.thetacore.agent.protocol.Message
import kotlinx.serialization.json.JsonElement

/** Result produced by a short-circuit or post-tool hook inside agent-core. */
data class HookToolResult(
    val text: String,
    val isError: Boolean = false,
    val effect: Effect? = null,
    val structured: JsonElement? = null,
)

/** Outcome of running [AgentRunHooks.beforeToolCall] for a single tool invocation. */
sealed interface ToolHookDecision {
    data object Proceed : ToolHookDecision
    data class RewriteArgs(val argsJson: String) : ToolHookDecision
    data class ShortCircuit(val result: HookToolResult) : ToolHookDecision
}

/**
 * Pure-JVM hook boundary consumed by [AgentRunLoop] and [LedgerToolExecutor].
 * The host bridges SDK `AgentHook` extensions (sorted by priority, disabled in recovery mode)
 * into this interface.
 */
interface AgentRunHooks {
    val hasCompactionHook: Boolean get() = false

    suspend fun beforeModelRequest(
        identity: RunIdentity,
        step: Int,
        request: ChatRequest,
    ): ChatRequest = request

    suspend fun beforeToolCall(
        identity: RunIdentity,
        callId: String,
        toolKey: String,
        modelToolName: String,
        argsJson: String,
    ): ToolHookDecision = ToolHookDecision.Proceed

    suspend fun afterToolCall(
        identity: RunIdentity,
        callId: String,
        toolKey: String,
        modelToolName: String,
        argsJson: String,
        result: HookToolResult,
    ): HookToolResult = result

    suspend fun onCompactContext(
        identity: RunIdentity,
        messages: List<Message>,
        reference: String,
        goal: String,
        contextWindowTokens: Long?,
    ): String? = null

    companion object {
        val NONE: AgentRunHooks = object : AgentRunHooks {}
    }
}
