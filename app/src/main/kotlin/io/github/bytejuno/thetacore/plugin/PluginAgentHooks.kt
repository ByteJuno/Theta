package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.ledger.Effect
import io.github.bytejuno.thetacore.agent.protocol.ChatRequest
import io.github.bytejuno.thetacore.agent.protocol.Message
import io.github.bytejuno.thetacore.agent.run.AgentRunHooks
import io.github.bytejuno.thetacore.agent.run.HookToolResult
import io.github.bytejuno.thetacore.agent.run.RunIdentity
import io.github.bytejuno.thetacore.agent.run.ToolCallAncestry
import io.github.bytejuno.thetacore.agent.run.ToolHookDecision
import io.github.bytejuno.thetacore.sdk.AgentHook
import io.github.bytejuno.thetacore.sdk.ContextCompactionHookContext
import io.github.bytejuno.thetacore.sdk.ModelRequestHookContext
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolCallDecision
import io.github.bytejuno.thetacore.sdk.ToolCallHookContext
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolResultHookContext
import io.github.bytejuno.thetacore.sdk.ToolSpec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal data class BoundAgentHook(
    val pluginId: String,
    val hook: AgentHook,
)

/**
 * Host aggregator for enabled plugins' [AgentHook] extensions.
 *
 * - Orders hooks by descending [AgentHook.priority], tie-broken deterministically by `pluginId` then `hook.id`.
 * - Automatically returns an empty hook list whenever [isRecoveryMode] returns `true` (DESIGN.md §7.1).
 * - Isolates non-cancellation exceptions per hook so one faulty hook never breaks the run loop.
 */
internal class HostAgentHookRegistry(
    private val provider: () -> List<BoundAgentHook>,
    private val isRecoveryMode: () -> Boolean = { false },
    private val timeoutMillis: Long = 5_000,
    private val onHookError: (pluginId: String, hookId: String, error: Throwable) -> Unit = { _, _, _ -> },
) : AgentRunHooks {

    private suspend fun <T> invokeHook(action: suspend () -> T): T {
        val ancestry = currentCoroutineContext()[ToolCallAncestry] ?: ToolCallAncestry()
        // The caller is suspended for the entire isolated callback. Hand off its execution
        // permit here, so a hook's child can run even when the process is at capacity. The
        // tracked dispatcher reacquires admission before the caller resumes or unwinds.
        return withSubagentCapacity {
            withContext(Dispatchers.IO) {
                ensureActive()
                // Copy only immutable host ancestry. The worker keeps its independent job,
                // dispatcher and hook-pool slot; it must not borrow the suspended tool lease.
                val worker = PluginWorker("theta-agent-hook", PluginWorkerPools.hooks) {
                    withContext(ancestry) { action() }
                }
                var finished = false
                try {
                    val result = worker.await(timeoutMillis) ?: error("Agent hook timed out")
                    finished = true
                    result.getOrThrow()
                } finally {
                    if (!finished) PluginWorker("theta-cancel-hook", PluginWorkerPools.cleanup) { worker.cancel() }
                }
            }
        }
    }

    fun activeHooks(): List<BoundAgentHook> {
        if (isRecoveryMode()) return emptyList()
        return provider()
            .sortedWith(
                compareByDescending<BoundAgentHook> { it.hook.priority }
                    .thenBy { it.pluginId }
                    .thenBy { it.hook.id },
            )
    }

    override val hasCompactionHook: Boolean
        get() = activeHooks().isNotEmpty()

    override suspend fun beforeModelRequest(
        identity: RunIdentity,
        step: Int,
        request: ChatRequest,
    ): ChatRequest {
        var current = request
        for ((pluginId, hook) in activeHooks()) {
            val ctx = object : ModelRequestHookContext {
                override val runId: String = identity.runId
                override val sessionId: String = identity.sessionId
                override val step: Int = step
                override val request = SdkProtocolBridge.toSdkChatRequest(current)
            }
            val patch = try {
                invokeHook { hook.beforeModelRequest(ctx) }
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                onHookError(pluginId, hook.id, error)
                null
            }
            if (patch != null) {
                current = try {
                    SdkProtocolBridge.applyPatch(current, patch)
                } catch (error: Throwable) {
                    currentCoroutineContext().ensureActive()
                    onHookError(pluginId, hook.id, error)
                    current
                }
            }
        }
        return current
    }

    override suspend fun beforeToolCall(
        identity: RunIdentity,
        callId: String,
        toolKey: String,
        modelToolName: String,
        argsJson: String,
    ): ToolHookDecision {
        val hooks = activeHooks()
        if (hooks.isEmpty()) return ToolHookDecision.Proceed
        val initialArgs = runCatching { Json.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return ToolHookDecision.Proceed
        var currentArgs = initialArgs
        var rewritten = false
        for ((pluginId, hook) in hooks) {
            val ctx = object : ToolCallHookContext {
                override val runId: String = identity.runId
                override val sessionId: String = identity.sessionId
                override val callId: String = callId
                override val toolKey: String = toolKey
                override val modelToolName: String = modelToolName
                override val args: JsonObject = currentArgs
            }
            val decision = try {
                invokeHook { hook.beforeToolCall(ctx) }
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                onHookError(pluginId, hook.id, error)
                ToolCallDecision.Proceed
            }
            when (decision) {
                ToolCallDecision.Proceed -> Unit
                is ToolCallDecision.RewriteArgs -> {
                    currentArgs = decision.args
                    rewritten = true
                }
                is ToolCallDecision.ShortCircuit -> {
                    val res = decision.result
                    return ToolHookDecision.ShortCircuit(
                        HookToolResult(
                            text = res.text,
                            isError = res.isError,
                            effect = res.effect?.let { Effect.valueOf(it.name) },
                            structured = res.structured,
                        ),
                    )
                }
            }
        }
        return if (rewritten) ToolHookDecision.RewriteArgs(currentArgs.toString()) else ToolHookDecision.Proceed
    }

    override suspend fun afterToolCall(
        identity: RunIdentity,
        callId: String,
        toolKey: String,
        modelToolName: String,
        argsJson: String,
        result: HookToolResult,
    ): HookToolResult {
        val hooks = activeHooks()
        if (hooks.isEmpty()) return result
        val args = runCatching { Json.parseToJsonElement(argsJson).jsonObject }.getOrDefault(JsonObject(emptyMap()))
        var currentSdk = ToolResult(
            text = result.text,
            structured = result.structured,
            isError = result.isError,
            effect = result.effect?.let { ToolEffect.valueOf(it.name) },
        )
        for ((pluginId, hook) in hooks) {
            val ctx = object : ToolResultHookContext {
                override val runId: String = identity.runId
                override val sessionId: String = identity.sessionId
                override val callId: String = callId
                override val toolKey: String = toolKey
                override val modelToolName: String = modelToolName
                override val args: JsonObject = args
                override val result: ToolResult = currentSdk
            }
            val updated = try {
                invokeHook { hook.afterToolCall(ctx) }
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                onHookError(pluginId, hook.id, error)
                null
            }
            if (updated != null) {
                currentSdk = updated
            }
        }
        return HookToolResult(
            text = currentSdk.text,
            isError = currentSdk.isError,
            effect = currentSdk.effect?.let { Effect.valueOf(it.name) },
            structured = currentSdk.structured,
        )
    }

    override suspend fun onCompactContext(
        identity: RunIdentity,
        messages: List<Message>,
        reference: String,
        goal: String,
        contextWindowTokens: Long?,
    ): String? {
        val hooks = activeHooks()
        if (hooks.isEmpty()) return null
        val toolNames = buildMap {
            messages.forEach { msg ->
                msg.parts.filterIsInstance<io.github.bytejuno.thetacore.agent.protocol.ContentPart.ToolCall>().forEach {
                    put(it.binding.callId, it.name)
                }
            }
        }
        val sdkMessages = messages.map { SdkProtocolBridge.toSdkMessage(it, toolNames) }
        for ((pluginId, hook) in hooks) {
            val ctx = object : ContextCompactionHookContext {
                override val runId: String = identity.runId
                override val sessionId: String = identity.sessionId
                override val reference: String = reference
                override val goal: String = goal
                override val messages = sdkMessages
                override val contextWindowTokens: Long? = contextWindowTokens
            }
            val summary = try {
                invokeHook { hook.onCompactContext(ctx) }
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                onHookError(pluginId, hook.id, error)
                null
            }
            if (!summary.isNullOrBlank()) return summary
        }
        return null
    }

    /**
     * Wraps a concrete SDK [Tool] for host execution so [AgentHook.beforeToolCall] and
     * [AgentHook.afterToolCall] preserve full [ToolResult] fidelity (including structured JSON
     * and media content) before ledger normalization.
     */
    fun wrapTool(
        delegate: Tool,
        toolKey: String,
        modelToolName: String,
    ): Tool = object : Tool {
        override val id: String get() = delegate.id
        override val spec: ToolSpec get() = delegate.spec

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            val hooks = activeHooks()
            if (hooks.isEmpty()) return delegate.call(args, env)
            var currentArgs = args
            for ((pluginId, hook) in hooks) {
                val ctx = object : ToolCallHookContext {
                    override val runId: String = env.runId
                    override val sessionId: String = env.sessionId
                    override val callId: String = env.callId
                    override val toolKey: String = toolKey
                    override val modelToolName: String = modelToolName
                    override val args: JsonObject = currentArgs
                }
                val decision = try {
                    invokeHook { hook.beforeToolCall(ctx) }
                } catch (error: Throwable) {
                    currentCoroutineContext().ensureActive()
                    onHookError(pluginId, hook.id, error)
                    ToolCallDecision.Proceed
                }
                when (decision) {
                    ToolCallDecision.Proceed -> Unit
                    is ToolCallDecision.RewriteArgs -> currentArgs = decision.args
                    is ToolCallDecision.ShortCircuit -> return decision.result
                }
            }
            var currentResult = delegate.call(currentArgs, env)
            for ((pluginId, hook) in hooks) {
                val ctx = object : ToolResultHookContext {
                    override val runId: String = env.runId
                    override val sessionId: String = env.sessionId
                    override val callId: String = env.callId
                    override val toolKey: String = toolKey
                    override val modelToolName: String = modelToolName
                    override val args: JsonObject = currentArgs
                    override val result: ToolResult = currentResult
                }
                val rewritten = try {
                    invokeHook { hook.afterToolCall(ctx) }
                } catch (error: Throwable) {
                    currentCoroutineContext().ensureActive()
                    onHookError(pluginId, hook.id, error)
                    null
                }
                if (rewritten != null) {
                    currentResult = rewritten
                }
            }
            return currentResult
        }
    }
}
