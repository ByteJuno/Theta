package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.protocol.BlobRef as ProtoBlobRef
import io.github.bytejuno.thetacore.agent.protocol.ChatRequest as ProtoChatRequest
import io.github.bytejuno.thetacore.agent.protocol.ContentPart as ProtoContentPart
import io.github.bytejuno.thetacore.agent.protocol.Credentials as ProtoCredentials
import io.github.bytejuno.thetacore.agent.protocol.Events as ProtoEvents
import io.github.bytejuno.thetacore.agent.protocol.FinishReason as ProtoFinishReason
import io.github.bytejuno.thetacore.agent.protocol.MediaContentReader
import io.github.bytejuno.thetacore.agent.protocol.MediaKind as ProtoMediaKind
import io.github.bytejuno.thetacore.agent.protocol.Message as ProtoMessage
import io.github.bytejuno.thetacore.agent.protocol.ModelErrorCode as ProtoModelErrorCode
import io.github.bytejuno.thetacore.agent.protocol.ModelEvent as ProtoModelEvent
import io.github.bytejuno.thetacore.agent.protocol.ModelExecutionMode as ProtoExecutionMode
import io.github.bytejuno.thetacore.agent.protocol.ModelProvider as ProtoModelProvider
import io.github.bytejuno.thetacore.agent.protocol.ModelTool as ProtoModelTool
import io.github.bytejuno.thetacore.agent.protocol.ReplayData as ProtoReplayData
import io.github.bytejuno.thetacore.agent.protocol.Role as ProtoRole
import io.github.bytejuno.thetacore.agent.protocol.ToolChoice as ProtoToolChoice
import io.github.bytejuno.thetacore.agent.protocol.blobRef as protoBlobRef
import io.github.bytejuno.thetacore.agent.protocol.callBinding as protoCallBinding
import io.github.bytejuno.thetacore.agent.protocol.chatRequest as protoChatRequest
import io.github.bytejuno.thetacore.agent.protocol.mediaPart as protoMediaPart
import io.github.bytejuno.thetacore.agent.protocol.message as protoMessage
import io.github.bytejuno.thetacore.agent.protocol.modelError as protoModelError
import io.github.bytejuno.thetacore.agent.protocol.modelTool as protoModelTool
import io.github.bytejuno.thetacore.agent.protocol.namedTool as protoNamedTool
import io.github.bytejuno.thetacore.agent.protocol.reasoningPart as protoReasoningPart
import io.github.bytejuno.thetacore.agent.protocol.replayData as protoReplayData
import io.github.bytejuno.thetacore.agent.protocol.textPart as protoTextPart
import io.github.bytejuno.thetacore.agent.protocol.tokenUsage as protoTokenUsage
import io.github.bytejuno.thetacore.agent.protocol.toolCallPart as protoToolCallPart
import io.github.bytejuno.thetacore.agent.protocol.toolResultPart as protoToolResultPart
import io.github.bytejuno.thetacore.sdk.ModelRequestPatch
import io.github.bytejuno.thetacore.sdk.protocol.BlobRef as SdkBlobRef
import io.github.bytejuno.thetacore.sdk.protocol.ChatRequest as SdkChatRequest
import io.github.bytejuno.thetacore.sdk.protocol.ContentPart as SdkContentPart
import io.github.bytejuno.thetacore.sdk.protocol.Credentials as SdkCredentials
import io.github.bytejuno.thetacore.sdk.protocol.MediaKind as SdkMediaKind
import io.github.bytejuno.thetacore.sdk.protocol.Message as SdkMessage
import io.github.bytejuno.thetacore.sdk.protocol.ModelEvent as SdkModelEvent
import io.github.bytejuno.thetacore.sdk.protocol.ModelInfo as SdkModelInfo
import io.github.bytejuno.thetacore.sdk.protocol.ModelProvider as SdkModelProvider
import io.github.bytejuno.thetacore.sdk.protocol.ReplayData as SdkReplayData
import io.github.bytejuno.thetacore.sdk.protocol.Role as SdkRole
import io.github.bytejuno.thetacore.sdk.protocol.ToolChoice as SdkToolChoice
import io.github.bytejuno.thetacore.sdk.protocol.blobRef as sdkBlobRef
import io.github.bytejuno.thetacore.sdk.protocol.chatRequest as sdkChatRequest
import io.github.bytejuno.thetacore.sdk.protocol.credentials as sdkCredentials
import io.github.bytejuno.thetacore.sdk.protocol.mediaPart as sdkMediaPart
import io.github.bytejuno.thetacore.sdk.protocol.message as sdkMessage
import io.github.bytejuno.thetacore.sdk.protocol.modelTool as sdkModelTool
import io.github.bytejuno.thetacore.sdk.protocol.namedTool as sdkNamedTool
import io.github.bytejuno.thetacore.sdk.protocol.reasoningPart as sdkReasoningPart
import io.github.bytejuno.thetacore.sdk.protocol.replayData as sdkReplayData
import io.github.bytejuno.thetacore.sdk.protocol.textPart as sdkTextPart
import io.github.bytejuno.thetacore.sdk.protocol.toolCallPart as sdkToolCallPart
import io.github.bytejuno.thetacore.sdk.protocol.toolResultPart as sdkToolResultPart
import java.util.UUID
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transform

/** Bridges API Level 2 SDK protocol types and agent-core internal protocol types. */
internal object SdkProtocolBridge {

    fun toSdkReplay(data: ProtoReplayData?): SdkReplayData? =
        data?.let { sdkReplayData(it.protocol, it.model, it.payload) }

    fun toProtoReplay(data: SdkReplayData?): ProtoReplayData? =
        data?.let { protoReplayData(it.protocol, it.model, it.payload) }

    fun toSdkBlob(blob: ProtoBlobRef): SdkBlobRef =
        sdkBlobRef(blob.id, blob.mimeType, blob.sizeBytes)

    fun toProtoBlob(blob: SdkBlobRef): ProtoBlobRef =
        protoBlobRef(blob.id, blob.mimeType, blob.sizeBytes)

    private fun toSdkBinding(binding: io.github.bytejuno.thetacore.agent.protocol.CallBinding) =
        io.github.bytejuno.thetacore.sdk.protocol.callBinding(binding.provider, binding.requestId,
            binding.responseId, binding.index, binding.wireId, binding.callId)

    fun toSdkContentPart(part: ProtoContentPart, toolNameLookup: Map<String, String> = emptyMap(),
        bindings: Map<String, io.github.bytejuno.thetacore.agent.protocol.CallBinding> = emptyMap()): SdkContentPart =
        when (part) {
            is ProtoContentPart.Opaque -> io.github.bytejuno.thetacore.sdk.protocol.opaquePart(toSdkReplay(part.replay))
            is ProtoContentPart.Text -> sdkTextPart(part.text, toSdkReplay(part.replay))
            is ProtoContentPart.Media -> sdkMediaPart(
                SdkMediaKind.valueOf(part.kind.name),
                toSdkBlob(part.blob),
                toSdkReplay(part.replay),
            )
            is ProtoContentPart.Reasoning -> sdkReasoningPart(part.summary, toSdkReplay(part.replay))
            is ProtoContentPart.ToolCall -> sdkToolCallPart(
                binding = toSdkBinding(part.binding),
                name = part.name,
                argsJson = part.argsJson,
                replay = toSdkReplay(part.replay),
            )
            is ProtoContentPart.ToolResult -> {
                val content = part.content.map { toSdkContentPart(it, toolNameLookup, bindings) }
                val binding = bindings[part.callId]
                if (binding != null) sdkToolResultPart(toSdkBinding(binding), toolNameLookup[part.callId].orEmpty(),
                    content, part.isError, toSdkReplay(part.replay))
                else sdkToolResultPart(part.callId, toolNameLookup[part.callId].orEmpty(),
                    content, part.isError, toSdkReplay(part.replay))
            }
        }

    fun toProtoContentPart(
        part: SdkContentPart,
        existingBindings: Map<String, io.github.bytejuno.thetacore.agent.protocol.CallBinding> = emptyMap(),
    ): ProtoContentPart? = when (part) {
        is SdkContentPart.Text -> protoTextPart(part.text, toProtoReplay(part.replay))
        is SdkContentPart.Media -> protoMediaPart(
            ProtoMediaKind.valueOf(part.kind.name),
            toProtoBlob(part.blob),
            toProtoReplay(part.replay),
        )
        is SdkContentPart.Reasoning -> protoReasoningPart(part.summary, toProtoReplay(part.replay))
        is SdkContentPart.ToolCall -> {
            val binding = existingBindings[part.callId] ?: run {
                val safeCallId = UUID.fromString(part.callId).toString()
                part.binding?.let {
                    require(it.callId == safeCallId) { "Call binding identity mismatch" }
                    protoCallBinding(it.provider, it.requestId, it.responseId, it.index, it.wireId, safeCallId)
                } ?: protoCallBinding("hook", "hook", null, 0, null, safeCallId)
            }
            protoToolCallPart(binding, part.name, part.argsJson, toProtoReplay(part.replay))
        }
        is SdkContentPart.ToolResult -> {
            val converted = part.content.map { nested ->
                require(nested is SdkContentPart.Text || nested is SdkContentPart.Media) { "Invalid tool result content" }
                requireNotNull(toProtoContentPart(nested, existingBindings))
            }
            object : ProtoContentPart.ToolResult {
                override val callId = part.callId
                override val text = converted.filterIsInstance<ProtoContentPart.Text>().joinToString("\n") { it.text }
                override val isError = part.isError
                override val content = converted
                override val replay = toProtoReplay(part.replay)
            }
        }
        is SdkContentPart.Opaque -> io.github.bytejuno.thetacore.agent.protocol.opaquePart(toProtoReplay(part.replay))
    }

    fun toSdkMessage(message: ProtoMessage, toolNameLookup: Map<String, String> = emptyMap(),
        bindings: Map<String, io.github.bytejuno.thetacore.agent.protocol.CallBinding> = emptyMap()): SdkMessage =
        sdkMessage(
            role = SdkRole.valueOf(message.role.name),
            parts = message.parts.map { toSdkContentPart(it, toolNameLookup, bindings) },
            cacheBreakpoint = message.cacheBreakpoint,
        )

    fun toProtoMessage(
        message: SdkMessage,
        existingBindings: Map<String, io.github.bytejuno.thetacore.agent.protocol.CallBinding> = emptyMap(),
    ): ProtoMessage = protoMessage(
        role = ProtoRole.valueOf(message.role.name),
        *message.parts.mapNotNull { toProtoContentPart(it, existingBindings) }.toTypedArray(),
        cacheBreakpoint = message.cacheBreakpoint,
    )

    fun toSdkChatRequest(request: ProtoChatRequest): SdkChatRequest {
        val toolNames = buildMap {
            request.messages.forEach { msg ->
                msg.parts.filterIsInstance<ProtoContentPart.ToolCall>().forEach { call ->
                    put(call.binding.callId, call.name)
                }
            }
        }
        val bindings = request.messages.flatMap { it.parts }.filterIsInstance<ProtoContentPart.ToolCall>()
            .associate { it.binding.callId to it.binding }
        return sdkChatRequest(request.model) {
            requestId = request.requestId
            system = request.system
            messages = request.messages.map { toSdkMessage(it, toolNames, bindings) }
            tools = request.tools.map { sdkModelTool(it.name, it.description, it.inputSchema) }
            toolChoice = when (val choice = request.toolChoice) {
                ProtoToolChoice.Auto -> SdkToolChoice.Auto
                ProtoToolChoice.None -> SdkToolChoice.None
                ProtoToolChoice.Required -> SdkToolChoice.Required
                is ProtoToolChoice.Named -> sdkNamedTool(choice.name)
            }
            parallelToolCalls = request.parallelToolCalls
            reasoningLevel = request.reasoningLevel
            maxOutputTokens = request.maxOutputTokens
            temperature = request.temperature
            topP = request.topP
            stopSequences = request.stopSequences
            responseSchema = request.responseSchema
            extraBody = request.extraBody
        }
    }

    fun applyPatch(base: ProtoChatRequest, patch: ModelRequestPatch): ProtoChatRequest {
        val existingBindings = buildMap {
            base.messages.forEach { msg ->
                msg.parts.filterIsInstance<ProtoContentPart.ToolCall>().forEach { call ->
                    put(call.binding.callId, call.binding)
                }
            }
        }
        return protoChatRequest(base.model) {
            requestId = base.requestId
            system = if (patch.hasSystem) patch.system else base.system
            messages = patch.messages?.map { toProtoMessage(it, existingBindings) } ?: base.messages
            tools = patch.tools?.map { protoModelTool(it.name, it.description, freezeHookJson(it.inputSchema) as kotlinx.serialization.json.JsonObject) } ?: base.tools
            toolChoice = patch.toolChoice?.let { choice ->
                when (choice) {
                    SdkToolChoice.Auto -> ProtoToolChoice.Auto
                    SdkToolChoice.None -> ProtoToolChoice.None
                    SdkToolChoice.Required -> ProtoToolChoice.Required
                    is SdkToolChoice.Named -> protoNamedTool(choice.name)
                }
            } ?: base.toolChoice
            parallelToolCalls = base.parallelToolCalls
            reasoningLevel = if (patch.hasReasoningLevel) patch.reasoningLevel else base.reasoningLevel
            maxOutputTokens = if (patch.hasMaxOutputTokens) patch.maxOutputTokens else base.maxOutputTokens
            temperature = if (patch.hasTemperature) patch.temperature else base.temperature
            topP = if (patch.hasTopP) patch.topP else base.topP
            stopSequences = patch.stopSequences ?: base.stopSequences
            responseSchema = base.responseSchema
            extraBody = patch.extraBody?.let { freezeHookJson(it) as kotlinx.serialization.json.JsonObject } ?: base.extraBody
        }.also { io.github.bytejuno.thetacore.agent.run.validateHistory(it.messages) }
    }

    fun toProtoEvent(event: SdkModelEvent): ProtoModelEvent? = when (event) {
        is SdkModelEvent.Started -> ProtoEvents.started(event.responseId, event.model)
        is SdkModelEvent.TextDelta -> ProtoEvents.text(event.index, event.text)
        is SdkModelEvent.ReasoningDelta -> ProtoEvents.reasoning(event.index, event.text)
        is SdkModelEvent.ToolCallStart -> ProtoEvents.toolStart(event.index, event.wireId, event.name)
        is SdkModelEvent.ToolCallDelta -> ProtoEvents.toolDelta(event.index, event.argsFragment)
        is SdkModelEvent.MediaPart -> ProtoEvents.media(
            event.index,
            ProtoMediaKind.valueOf(event.kind.name),
            toProtoBlob(event.blob),
        )
        is SdkModelEvent.OpaquePart -> ProtoEvents.opaque(event.index)
        is SdkModelEvent.PartEnd -> ProtoEvents.end(event.index, toProtoReplay(event.replay), event.complete)
        is SdkModelEvent.Usage -> ProtoEvents.usage(
            protoTokenUsage(
                inputTokens = event.usage.inputTokens,
                cacheReadTokens = event.usage.cacheReadTokens,
                cacheWriteTokens = event.usage.cacheWriteTokens,
                outputTokens = event.usage.outputTokens,
                reasoningTokens = event.usage.reasoningTokens,
            ),
        )
        is SdkModelEvent.KeepAlive -> ProtoEvents.keepAlive()
        is SdkModelEvent.Finished -> ProtoEvents.finished(
            ProtoFinishReason.valueOf(event.reason.name),
            event.rawReason,
        )
        is SdkModelEvent.Failed -> ProtoEvents.failed(
            protoModelError(
                code = ProtoModelErrorCode.valueOf(event.error.code.name),
                message = event.error.message,
                httpStatus = event.error.httpStatus,
                retryAfterMs = event.error.retryAfterMs,
                param = event.error.param,
            ),
        )
    }

    fun toSdkCredentials(credentials: ProtoCredentials, accountId: String = ""): SdkCredentials =
        sdkCredentials(accountId) { credentials.accessToken() }
}

/**
 * Adapts a plugin-registered [SdkModelProvider] into an `agent-core` [ProtoModelProvider].
 */
internal class SdkModelProviderBridge(
    private val pluginId: String,
    private val delegate: SdkModelProvider,
    private val modelsById: Map<String, SdkModelInfo> = emptyMap(),
    @Suppress("unused") private val mediaReader: MediaContentReader? = null,
    private val extensionId: String = delegate.id,
    private val callbackPool: PluginWorkerPool = PluginWorkerPools.enable,
    private val callbackTimeoutMillis: Long = 5_000,
) : ProtoModelProvider {

    init { require(callbackTimeoutMillis in 1..5_000) }

    override fun contextConfigurationKey(): String = "plugin:$pluginId/$extensionId"

    override suspend fun resolveExecutionMode(request: ProtoChatRequest): ProtoExecutionMode {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val worker = PluginWorker("theta-provider-mode", callbackPool) {
            ProtoExecutionMode.valueOf(delegate.executionMode(SdkProtocolBridge.toSdkChatRequest(request)).name)
        }
        var finished = false
        try {
            val outcome = worker.await(callbackTimeoutMillis) ?: error("Provider execution mode timed out")
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            finished = true
            return outcome.getOrThrow()
        } finally {
            if (!finished) PluginWorker("theta-cancel-provider-mode", PluginWorkerPools.cleanup) { worker.cancel() }
        }
    }

    override fun canReplay(data: ProtoReplayData, targetModel: String): Boolean =
        runCatching {
            delegate.canReplay(SdkProtocolBridge.toSdkReplay(data)!!, targetModel)
        }.getOrDefault(false)

    override suspend fun resolveReplayCompatibility(messages: List<ProtoMessage>, targetModel: String): Boolean {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        // One deadline covers all parts, including nested result replay. A timed-out callback
        // cannot approve the request later, and retains its worker until it actually returns.
        val worker = PluginWorker("theta-provider-replay", callbackPool) {
            canReplayMessages(messages, targetModel)
        }
        var finished = false
        try {
            val outcome = worker.await(callbackTimeoutMillis) ?: return false
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            finished = true
            return outcome.getOrDefault(false)
        } finally {
            if (!finished) PluginWorker("theta-cancel-provider-replay", PluginWorkerPools.cleanup) { worker.cancel() }
        }
    }

    override fun supportsMediaInput(kind: ProtoMediaKind, model: String): Boolean {
        val kinds = modelsById[model]?.inputKinds ?: return true
        return SdkMediaKind.valueOf(kind.name) in kinds
    }

    override fun supportsToolResultMedia(kind: ProtoMediaKind, model: String): Boolean {
        return modelsById[model]?.tools?.mediaInResults == true && supportsMediaInput(kind, model)
    }

    override fun chat(request: ProtoChatRequest, auth: ProtoCredentials): Flow<ProtoModelEvent> {
        val sdkRequest = SdkProtocolBridge.toSdkChatRequest(request)
        val sdkAuth = SdkProtocolBridge.toSdkCredentials(auth, accountId = "$pluginId/$extensionId")
        return delegate.chat(sdkRequest, sdkAuth).transform { sdkEvent ->
            SdkProtocolBridge.toProtoEvent(sdkEvent)?.let { emit(it) }
        }
    }
}
