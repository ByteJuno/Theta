package io.github.bytejuno.thetacore.sdk

import io.github.bytejuno.thetacore.sdk.protocol.ChatRequest
import io.github.bytejuno.thetacore.sdk.protocol.FinishReason
import io.github.bytejuno.thetacore.sdk.protocol.ModelError
import io.github.bytejuno.thetacore.sdk.protocol.ModelEvent
import io.github.bytejuno.thetacore.sdk.protocol.Role
import io.github.bytejuno.thetacore.sdk.protocol.TokenUsage
import io.github.bytejuno.thetacore.sdk.protocol.chatRequest
import io.github.bytejuno.thetacore.sdk.protocol.immutableCopy
import io.github.bytejuno.thetacore.sdk.protocol.message
import io.github.bytejuno.thetacore.sdk.protocol.textPart
import kotlinx.coroutines.flow.Flow

/** Summary of a host-configured or plugin-registered model available for direct inference (API Level 2). */
interface ConfiguredModelSummary {
    val providerId: String
    val providerName: String
    val modelId: String
    val displayName: String
    val isActive: Boolean
}

fun configuredModelSummary(
    providerId: String,
    providerName: String,
    modelId: String,
    displayName: String = modelId,
    isActive: Boolean = false,
): ConfiguredModelSummary = ConfiguredModelSummaryImpl(
    providerId = providerId,
    providerName = providerName,
    modelId = modelId,
    displayName = displayName,
    isActive = isActive,
)

/** Tool call collected from a non-streaming [ModelBridge.complete] call. */
interface ModelBridgeToolCall {
    val callId: String
    val name: String
    val argsJson: String
}

fun modelBridgeToolCall(
    callId: String,
    name: String,
    argsJson: String,
): ModelBridgeToolCall = ModelBridgeToolCallImpl(callId, name, argsJson)

/** Aggregated result returned by [ModelBridge.complete]. */
interface ModelCompletionResult {
    val providerId: String
    val modelId: String
    val text: String
    val reasoning: String
    val toolCalls: List<ModelBridgeToolCall>
    val usage: TokenUsage?
    val finishReason: FinishReason?
    val error: ModelError?
    val isSuccess: Boolean get() = error == null
}

fun modelCompletionResult(
    providerId: String,
    modelId: String,
    text: String,
    reasoning: String = "",
    toolCalls: List<ModelBridgeToolCall> = emptyList(),
    usage: TokenUsage? = null,
    finishReason: FinishReason? = FinishReason.STOP,
    error: ModelError? = null,
): ModelCompletionResult = ModelCompletionResultImpl(
    providerId = providerId,
    modelId = modelId,
    text = text,
    reasoning = reasoning,
    toolCalls = immutableCopy(toolCalls),
    usage = usage,
    finishReason = finishReason,
    error = error,
)

/**
 * Host direct bridge on [PluginContext] for streaming or non-streaming inference
 * against the host's currently active or any specified configured model (API Level 2).
 */
interface ModelBridge {
    suspend fun listModels(): List<ConfiguredModelSummary>
    suspend fun activeModel(): ConfiguredModelSummary?

    /**
     * Streams [ModelEvent]s from the specified model, or the host's active chat model
     * when [providerId] / [modelId] are omitted.
     */
    fun stream(
        request: ChatRequest,
        providerId: String? = null,
        modelId: String? = null,
    ): Flow<ModelEvent>

    /** Runs a non-streaming completion by collecting the model stream into [ModelCompletionResult]. */
    suspend fun complete(
        request: ChatRequest,
        providerId: String? = null,
        modelId: String? = null,
    ): ModelCompletionResult

    /** Convenience helper for single-turn text completion. */
    suspend fun completeText(
        prompt: String,
        system: String? = null,
        providerId: String? = null,
        modelId: String? = null,
    ): ModelCompletionResult {
        val targetModel = modelId?.takeIf { it.isNotBlank() } ?: "active"
        val req = chatRequest(targetModel) {
            this.system = system
            this.messages = listOf(message(Role.USER, textPart(prompt)))
        }
        return complete(req, providerId = providerId, modelId = modelId)
    }
}

internal object UnsupportedModelBridge : ModelBridge {
    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("ModelBridge is not available in this PluginContext")

    override suspend fun listModels(): List<ConfiguredModelSummary> = unsupported()
    override suspend fun activeModel(): ConfiguredModelSummary? = unsupported()
    override fun stream(request: ChatRequest, providerId: String?, modelId: String?): Flow<ModelEvent> = unsupported()
    override suspend fun complete(request: ChatRequest, providerId: String?, modelId: String?): ModelCompletionResult = unsupported()
}

private class ConfiguredModelSummaryImpl(
    override val providerId: String,
    override val providerName: String,
    override val modelId: String,
    override val displayName: String,
    override val isActive: Boolean,
) : ConfiguredModelSummary

private class ModelBridgeToolCallImpl(
    override val callId: String,
    override val name: String,
    override val argsJson: String,
) : ModelBridgeToolCall

private class ModelCompletionResultImpl(
    override val providerId: String,
    override val modelId: String,
    override val text: String,
    override val reasoning: String,
    override val toolCalls: List<ModelBridgeToolCall>,
    override val usage: TokenUsage?,
    override val finishReason: FinishReason?,
    override val error: ModelError?,
) : ModelCompletionResult
