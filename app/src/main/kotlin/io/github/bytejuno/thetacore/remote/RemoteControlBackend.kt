package io.github.bytejuno.thetacore.remote

import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.mcp.McpCalls
import io.github.bytejuno.thetacore.plugin.FrozenToolCatalog
import io.github.bytejuno.thetacore.agent.mcp.McpServerToolDescriptor
import io.github.bytejuno.thetacore.agent.mcp.McpServerToolProvider
import io.github.bytejuno.thetacore.agent.mcp.McpServerToolResult
import io.github.bytejuno.thetacore.sdk.SubagentRunResult
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.subagentTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal data class RemoteSessionEvent(
    val eventType: String,
    val data: JsonObject,
)

internal data class RemoteMessageRequest(
    val text: String,
    val systemPrompt: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
)

internal data class RemoteRunAccepted(
    val sessionId: String,
    val runId: String,
    val status: String = "accepted",
)

internal data class RemoteSessionItem(
    val sessionId: String,
    val title: String,
)

internal data class RemoteStatusSnapshot(
    val ok: Boolean,
    val activeProviderId: String?,
    val activeModelId: String?,
    val toolCount: Int,
    val toolNames: List<String>,
    val recoverySuspended: Boolean,
)

/** Injectable backend seam for HTTP+SSE, MCP Server, and Android Intent direct control. */
internal interface RemoteControlBackend : McpServerToolProvider {
    suspend fun status(): RemoteStatusSnapshot
    suspend fun listSessions(): List<RemoteSessionItem>
    suspend fun createSession(title: String? = null): RemoteSessionItem
    suspend fun sendMessage(sessionId: String, request: RemoteMessageRequest): RemoteRunAccepted
    suspend fun runSubagent(templateId: String?, prompt: String, systemPrompt: String? = null): SubagentRunResult
    fun subscribeSessionEvents(sessionId: String): Flow<RemoteSessionEvent>
    suspend fun stopSession(sessionId: String): Boolean
}

/**
 * Production backend wiring remote HTTP/SSE/MCP/Intent control into [ThetaApplication]'s
 * unified host tool catalog, model bridge, and session/subagent bridge.
 */
internal class HostRemoteControlBackend(
    private val app: ThetaApplication,
    private val recoverySuspendedProvider: () -> Boolean,
) : RemoteControlBackend {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val eventStreams = ConcurrentHashMap<String, MutableSharedFlow<RemoteSessionEvent>>()
    private val activeRuns = ConcurrentHashMap<String, Job>()

    private fun streamFor(sessionId: String): MutableSharedFlow<RemoteSessionEvent> =
        eventStreams.computeIfAbsent(sessionId) {
            MutableSharedFlow(replay = 32, extraBufferCapacity = 256)
        }

    override suspend fun status(): RemoteStatusSnapshot {
        val activeModel = runCatching { app.capabilityBridges.models.activeModel() }.getOrNull()
        val tools = runCatching { listTools() }.getOrDefault(emptyList())
        return RemoteStatusSnapshot(
            ok = !recoverySuspendedProvider(),
            activeProviderId = activeModel?.providerId,
            activeModelId = activeModel?.modelId,
            toolCount = tools.size,
            toolNames = tools.map { it.name },
            recoverySuspended = recoverySuspendedProvider(),
        )
    }

    override suspend fun listSessions(): List<RemoteSessionItem> =
        app.sessionBridge.listSessions(limit = 100).map { s ->
            RemoteSessionItem(sessionId = s.sessionId, title = s.title.orEmpty())
        }

    override suspend fun createSession(title: String?): RemoteSessionItem {
        val id = app.sessionBridge.createSession(title)
        return RemoteSessionItem(sessionId = id, title = title?.trim().orEmpty())
    }

    override suspend fun sendMessage(sessionId: String, request: RemoteMessageRequest): RemoteRunAccepted {
        val runId = UUID.randomUUID().toString()
        val events = streamFor(sessionId)
        val hasOverrides = !request.systemPrompt.isNullOrBlank() ||
            !request.providerId.isNullOrBlank() ||
            !request.modelId.isNullOrBlank()

        val job = scope.launch {
            events.emit(
                RemoteSessionEvent(
                    "started",
                    buildJsonObject {
                        put("sessionId", sessionId)
                        put("runId", runId)
                    },
                ),
            )
            try {
                val result = if (hasOverrides) {
                    app.sessionBridge.runSubagent(
                        subagentTask(request.text) {
                            this.systemPrompt = request.systemPrompt
                            this.providerId = request.providerId
                            this.modelId = request.modelId
                            this.parentSessionId = sessionId
                        },
                    )
                } else {
                    app.sessionBridge.sendMessage(sessionId, request.text)
                }
                if (result.outputText.isNotEmpty()) {
                    events.emit(
                        RemoteSessionEvent(
                            "text_delta",
                            buildJsonObject {
                                put("sessionId", sessionId)
                                put("runId", runId)
                                put("text", result.outputText)
                            },
                        ),
                    )
                }
                events.emit(
                    RemoteSessionEvent(
                        "done",
                        buildJsonObject {
                            put("sessionId", sessionId)
                            put("runId", runId)
                            put("status", result.status.name.lowercase())
                            put("reason", result.reason)
                            put("text", result.outputText)
                        },
                    ),
                )
            } catch (cancelled: CancellationException) {
                events.emit(
                    RemoteSessionEvent(
                        "done",
                        buildJsonObject {
                            put("sessionId", sessionId)
                            put("runId", runId)
                            put("status", "stopped")
                            put("reason", "cancelled")
                        },
                    ),
                )
                throw cancelled
            } catch (error: Exception) {
                events.emit(
                    RemoteSessionEvent(
                        "error",
                        buildJsonObject {
                            put("sessionId", sessionId)
                            put("runId", runId)
                            put("message", error.message ?: error.javaClass.simpleName)
                        },
                    ),
                )
            } finally {
                activeRuns.remove(sessionId)
            }
        }
        activeRuns.put(sessionId, job)?.cancel()
        return RemoteRunAccepted(sessionId = sessionId, runId = runId)
    }

    override suspend fun runSubagent(templateId: String?, prompt: String, systemPrompt: String?): SubagentRunResult =
        app.sessionBridge.runSubagent(
            subagentTask(prompt) {
                this.templateId = templateId?.trim()?.takeIf { it.isNotEmpty() }
                this.systemPrompt = systemPrompt?.trim()?.takeIf { it.isNotEmpty() }
            },
        )

    override fun subscribeSessionEvents(sessionId: String): Flow<RemoteSessionEvent> =
        streamFor(sessionId).asSharedFlow()

    override suspend fun stopSession(sessionId: String): Boolean {
        val job = activeRuns.remove(sessionId)
        val stoppedLocal = if (job != null) {
            job.cancel()
            true
        } else {
            false
        }
        val execId = app.chat.state.value.activeExecutionIds[sessionId]
        if (execId != null) {
            runCatching { app.chat.stop(execId) }
        }
        return stoppedLocal || execId != null
    }

    override suspend fun listTools(): List<McpServerToolDescriptor> {
        val service = app.hostTools()
        return service.catalog.registeredDefinitions()
            .sortedBy { it.toolKey }
            .map { def ->
                val schema = runCatching { Json.parseToJsonElement(def.inputSchema).jsonObject }
                    .getOrDefault(buildJsonObject { put("type", "object") })
                McpServerToolDescriptor(
                    name = def.toolKey,
                    description = def.description,
                    inputSchema = schema,
                )
            }
    }

    override suspend fun callTool(name: String, arguments: JsonObject): McpServerToolResult {
        return invokeRemoteTool(app.hostTools().catalog, app.mcp.calls, name, arguments)
    }
}

internal suspend fun invokeRemoteTool(catalog: FrozenToolCatalog, calls: McpCalls, name: String,
    arguments: JsonObject): McpServerToolResult {
    val defs = catalog.registeredDefinitions()
    val matched = defs.firstOrNull { it.toolKey == name }
        ?: defs.firstOrNull { it.toolKey == "host/$name" }
        ?: defs.firstOrNull { it.modelName == name }
    // Only catalog identifiers may appear in the history. Incoming names can be arbitrary text.
    return calls.record(null, matched?.toolKey, McpServerToolResult::isError) {
        val key = matched?.toolKey ?: return@record McpServerToolResult("Tool not found: $name", isError = true)
        val tool = catalog.toolForKey(key)
            ?: return@record McpServerToolResult("Tool implementation unavailable: $key", isError = true)
        callResolved(tool, arguments)
    }
}

private suspend fun callResolved(tool: Tool, arguments: JsonObject): McpServerToolResult {
    val env = ToolEnv(
        runId = "remote-" + UUID.randomUUID().toString().take(8),
        sessionId = "remote-control",
        callId = UUID.randomUUID().toString(),
        unattended = true,
        onProgress = { _, _ -> },
        onApproval = { _, _ -> true },
    )
    val res: ToolResult = tool.call(arguments, env)
    return McpServerToolResult(
        text = res.text,
        isError = res.isError,
        structuredContent = res.structured,
    )
}
