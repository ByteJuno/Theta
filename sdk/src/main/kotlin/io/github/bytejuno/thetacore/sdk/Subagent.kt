package io.github.bytejuno.thetacore.sdk

import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import io.github.bytejuno.thetacore.sdk.protocol.BlobStore
import io.github.bytejuno.thetacore.sdk.protocol.immutableCopy
import java.util.Collections

/**
 * Reusable subagent role definition registered by a plugin (API Level 2).
 *
 * The host automatically exposes each registered template as a delegation tool named
 * `subagent/<id>` in the tool catalog, in addition to the general `host/subagent_run` tool.
 */
interface SubagentTemplate : Extension {
    val displayName: String
    val description: String
    val systemPrompt: String
    val preferredProviderId: String? get() = null
    val preferredModelId: String? get() = null
    /** Optional allowlist of global tool keys (e.g. `host/clock`). `null` inherits available tools. */
    val allowedTools: Set<String>? get() = null
    val reasoningLevel: String? get() = null
    val maxSteps: Int? get() = null
}

interface SessionSummary {
    val sessionId: String
    val title: String?
    val updatedAtMillis: Long
}

fun sessionSummary(sessionId: String, title: String? = null, updatedAtMillis: Long = 0L): SessionSummary =
    SessionSummaryImpl(sessionId, title, updatedAtMillis)

enum class SubagentStatus { COMPLETED, PAUSED, FAILED, CANCELLED }

interface SubagentTaskRequest {
    val prompt: String
    val templateId: String?
    val systemPrompt: String?
    val providerId: String?
    val modelId: String?
    val allowedTools: Set<String>?
    val reasoningLevel: String?
    val maxSteps: Int?
    val parentSessionId: String?
    val inputBlobs: List<BlobRef>
}

class SubagentTaskBuilder(val prompt: String) {
    var templateId: String? = null
    var systemPrompt: String? = null
    var providerId: String? = null
    var modelId: String? = null
    var allowedTools: Set<String>? = null
    var reasoningLevel: String? = null
    var maxSteps: Int? = null
    var parentSessionId: String? = null
    var inputBlobs: List<BlobRef> = emptyList()

    fun build(): SubagentTaskRequest {
        require(prompt.isNotBlank()) { "Subagent prompt must not be blank" }
        require(maxSteps == null || maxSteps!! > 0) { "maxSteps must be positive" }
        return SubagentTaskRequestImpl(
            prompt = prompt,
            templateId = templateId?.trim()?.takeIf { it.isNotEmpty() },
            systemPrompt = systemPrompt,
            providerId = providerId?.trim()?.takeIf { it.isNotEmpty() },
            modelId = modelId?.trim()?.takeIf { it.isNotEmpty() },
            allowedTools = allowedTools?.let { Collections.unmodifiableSet(LinkedHashSet(it)) },
            reasoningLevel = reasoningLevel?.trim()?.takeIf { it.isNotEmpty() },
            maxSteps = maxSteps,
            parentSessionId = parentSessionId?.trim()?.takeIf { it.isNotEmpty() },
            inputBlobs = immutableCopy(inputBlobs),
        )
    }
}

fun subagentTask(prompt: String, configure: SubagentTaskBuilder.() -> Unit = {}): SubagentTaskRequest =
    SubagentTaskBuilder(prompt).apply(configure).build()

interface SubagentRunResult {
    val sessionId: String
    val runId: String
    val status: SubagentStatus
    val outputText: String
    val reason: String
    val steps: Int
    /** Blobs produced or attached by the subagent run, readable through the shared [BlobStore]. */
    val blobs: List<BlobRef>
}

fun subagentRunResult(
    sessionId: String,
    runId: String,
    status: SubagentStatus,
    outputText: String,
    reason: String = "",
    steps: Int = 0,
    blobs: List<BlobRef> = emptyList(),
): SubagentRunResult = SubagentRunResultImpl(sessionId, runId, status, outputText, reason, steps, immutableCopy(blobs))

/**
 * Host bridge on [PluginContext] for session management and concurrent multi-subagent orchestration.
 */
interface SessionBridge {
    suspend fun createSession(title: String? = null): String
    suspend fun listSessions(limit: Int = 50): List<SessionSummary>
    suspend fun sendMessage(
        sessionId: String,
        text: String,
        blobs: List<BlobRef> = emptyList(),
    ): SubagentRunResult

    suspend fun runSubagent(request: SubagentTaskRequest): SubagentRunResult
    suspend fun runSubagents(requests: List<SubagentTaskRequest>): List<SubagentRunResult>
}

internal object UnsupportedSessionBridge : SessionBridge {
    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("SessionBridge is not available in this PluginContext")

    override suspend fun createSession(title: String?): String = unsupported()
    override suspend fun listSessions(limit: Int): List<SessionSummary> = unsupported()
    override suspend fun sendMessage(sessionId: String, text: String, blobs: List<BlobRef>): SubagentRunResult = unsupported()
    override suspend fun runSubagent(request: SubagentTaskRequest): SubagentRunResult = unsupported()
    override suspend fun runSubagents(requests: List<SubagentTaskRequest>): List<SubagentRunResult> = unsupported()
}

private class SessionSummaryImpl(
    override val sessionId: String,
    override val title: String?,
    override val updatedAtMillis: Long,
) : SessionSummary

private class SubagentTaskRequestImpl(
    override val prompt: String,
    override val templateId: String?,
    override val systemPrompt: String?,
    override val providerId: String?,
    override val modelId: String?,
    override val allowedTools: Set<String>?,
    override val reasoningLevel: String?,
    override val maxSteps: Int?,
    override val parentSessionId: String?,
    override val inputBlobs: List<BlobRef>,
) : SubagentTaskRequest

private class SubagentRunResultImpl(
    override val sessionId: String,
    override val runId: String,
    override val status: SubagentStatus,
    override val outputText: String,
    override val reason: String,
    override val steps: Int,
    override val blobs: List<BlobRef>,
) : SubagentRunResult
