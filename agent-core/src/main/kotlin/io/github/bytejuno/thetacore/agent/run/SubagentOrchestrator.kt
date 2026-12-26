package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.FrozenDefinition
import io.github.bytejuno.thetacore.agent.protocol.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Pure-JVM specification for launching a child subagent run. */
data class SubagentRequestSpec(
    val prompt: String,
    val systemPrompt: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val allowedToolKeys: Set<String>? = null,
    val reasoningLevel: String? = null,
    val maxSteps: Int? = null,
    val parentSessionId: String? = null,
    val inputBlobs: List<BlobRef> = emptyList(),
)

/** Outcome returned from a child subagent run back to its parent run or plugin caller. */
data class SubagentOutcome(
    val sessionId: String,
    val runId: String,
    val state: RunState,
    val outputText: String,
    val reason: String,
    val steps: Int,
    val blobs: List<BlobRef> = emptyList(),
)

/** Prepared runtime resources for one isolated child subagent run. */
class SubagentRunContext(
    val sessionId: String,
    val runId: String,
    val target: ModelTarget,
    val request: ChatRequest,
    val history: RunHistory,
    val executor: LedgerToolExecutor,
    val hooks: AgentRunHooks = AgentRunHooks.NONE,
    val limits: RunLimits = RunLimits(),
    val timeouts: EventTimeouts = EventTimeouts(),
    val collectBlobs: suspend (sessionId: String, runId: String, messages: List<Message>) -> List<BlobRef> = { _, _, _ -> emptyList() },
    val onClose: () -> Unit = {},
    val journal: RunJournal = MemoryRunJournal(),
    val onResult: (RunResult) -> Unit = {},
    val onInterrupted: () -> Unit = {},
    val onActivity: () -> Unit = {},
)

/**
 * Pure-JVM multi-subagent orchestrator supporting single and concurrent fan-out execution.
 *
 * Cancelling the enclosing coroutine cancels all in-flight child runs simultaneously.
 * Child outputs and shared [BlobRef]s are returned cleanly back to the parent run.
 */
class SubagentOrchestrator(
    private val prepareRun: suspend (SubagentRequestSpec) -> SubagentRunContext,
) {
    suspend fun runOne(spec: SubagentRequestSpec): SubagentOutcome {
        val ctx = prepareRun(spec)
        try {
            val identity = RunIdentity(
                taskChainId = "subagent:${ctx.runId}",
                sessionId = ctx.sessionId,
                runId = ctx.runId,
                unattended = true,
            )
            val result = AgentRunLoop(
                identity = identity,
                target = ctx.target,
                request = ctx.request,
                history = ctx.history,
                tools = ctx.executor,
                limits = spec.maxSteps?.let { ctx.limits.copy(maxSteps = it) } ?: ctx.limits,
                timeouts = ctx.timeouts,
                hooks = ctx.hooks,
                journal = ctx.journal,
                onEvent = { _, _ -> ctx.onActivity() },
            ).run()
            ctx.onResult(result)
            val messages = ctx.history.runSnapshot().messages
            val outputText = extractSubagentOutput(messages)
            val blobs = collectSubagentBlobs(ctx, messages)
            return SubagentOutcome(
                sessionId = ctx.sessionId,
                runId = ctx.runId,
                state = result.state,
                outputText = outputText,
                reason = result.reason,
                steps = result.steps,
                blobs = blobs,
            )
        } catch (cancelled: CancellationException) {
            ctx.onInterrupted()
            throw cancelled
        } catch (error: Exception) {
            ctx.onInterrupted()
            throw error
        } finally {
            ctx.onClose()
        }
    }

    /** Executes all subagent requests concurrently and preserves input ordering in results. */
    suspend fun runAll(specs: List<SubagentRequestSpec>): List<SubagentOutcome> = coroutineScope {
        specs.map { spec -> async { runOne(spec) } }.awaitAll()
    }

    private suspend fun collectSubagentBlobs(ctx: SubagentRunContext, messages: List<Message>): List<BlobRef> {
        val fromMessages = messages
            .filter { it.role != Role.USER }
            .flatMap { msg ->
                msg.parts.flatMap { part ->
                    when (part) {
                        is ContentPart.Media -> listOf(part.blob)
                        is ContentPart.ToolResult -> part.content.filterIsInstance<ContentPart.Media>().map { it.blob }
                        else -> emptyList()
                    }
                }
            }
        val extra = runCatching { ctx.collectBlobs(ctx.sessionId, ctx.runId, messages) }.getOrDefault(emptyList())
        return (fromMessages + extra).distinctBy { it.id }
    }

    companion object {
        fun extractSubagentOutput(messages: List<Message>): String {
            val lastAssistant = messages.lastOrNull { msg ->
                msg.role == Role.ASSISTANT && msg.parts.any { it is ContentPart.Text && it.text.isNotBlank() }
            } ?: return ""
            return lastAssistant.parts
                .filterIsInstance<ContentPart.Text>()
                .map { it.text }
                .filter { it.isNotBlank() }
                .joinToString("\n")
        }

        fun filterDefinitions(
            allDefinitions: List<FrozenDefinition>,
            allowedToolKeys: Set<String>?,
        ): List<FrozenDefinition> {
            if (allowedToolKeys == null) return allDefinitions
            return allDefinitions.filter { it.toolKey in allowedToolKeys || it.modelName in allowedToolKeys }
        }

        fun buildChildRequest(
            model: String,
            systemPrompt: String?,
            definitions: List<FrozenDefinition>,
            reasoningLevel: String? = null,
            baseRequest: ChatRequest = chatRequest(model),
            ownerDisplayNames: Map<String, String> = emptyMap(),
        ): ChatRequest = object : ChatRequest by baseRequest {
            override val requestId = UUID.randomUUID().toString()
            override val model = model
            override val system = systemPrompt?.trim()?.takeIf { it.isNotEmpty() }
            override val reasoningLevel = reasoningLevel ?: baseRequest.reasoningLevel
            override val tools = io.github.bytejuno.thetacore.agent.execution.CatalogProjection
                .project(definitions, ownerDisplayNames)
                .exposedTools
        }
    }
}
