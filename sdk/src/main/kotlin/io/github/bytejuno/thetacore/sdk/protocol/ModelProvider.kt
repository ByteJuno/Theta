package io.github.bytejuno.thetacore.sdk.protocol

import io.github.bytejuno.thetacore.sdk.Extension
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject

/** Public API Level 2 model provider extension point (see PROTOCOL.md §2). */
interface ModelProvider : Extension {
    val displayName: String
    val authMethods: List<AuthMethod> get() = listOf(AuthMethod.None)

    /** Returns models offered by this provider; host aggregates them in the model picker. */
    suspend fun listModels(auth: Credentials): List<ModelInfo>

    /** Declares whether this request may execute provider-side server tools. */
    fun executionMode(request: ChatRequest): ModelExecutionMode = ModelExecutionMode.MAY_EXECUTE_SERVER_TOOLS

    /** Returns true only when this provider can consume [data] verbatim for [targetModel]. */
    fun canReplay(data: ReplayData, targetModel: String): Boolean = false

    /** Cold stream: each collection starts one model invocation. Cancellation must abort work. */
    fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent>
}

enum class ModelExecutionMode { GENERATION_ONLY, MAY_EXECUTE_SERVER_TOOLS }
enum class Role { USER, ASSISTANT, TOOL }
enum class MediaKind { IMAGE, AUDIO, DOCUMENT, VIDEO }
enum class SchemaProfile { FULL, NO_TOP_LEVEL_COMBINATORS, BASIC }

enum class FinishReason {
    STOP,
    TOOL_CALLS,
    LENGTH,
    CONTEXT_EXCEEDED,
    PAUSED,
    REFUSAL,
    CONTENT_FILTER,
    OTHER,
}

enum class ModelErrorCode {
    AUTH,
    RATE_LIMIT,
    QUOTA,
    OVERLOADED,
    SERVER,
    NETWORK,
    TIMEOUT,
    CONTEXT_TOO_LONG,
    UNSUPPORTED_PARAMETER,
    INVALID_REQUEST,
    MODEL_NOT_FOUND,
    CONTENT_BLOCKED,
    PROTOCOL,
    UNKNOWN,
}

interface OAuthConfig {
    val clientId: String
    val authorizationUrl: String?
    val deviceCodeUrl: String?
    val tokenUrl: String
    val scopes: List<String>
}

class OAuthConfigBuilder(val clientId: String, val tokenUrl: String) {
    var authorizationUrl: String? = null
    var deviceCodeUrl: String? = null
    var scopes: List<String> = emptyList()

    fun build(): OAuthConfig {
        require(clientId.isNotBlank()) { "clientId must not be blank" }
        require(tokenUrl.isNotBlank()) { "tokenUrl must not be blank" }
        return OAuthConfigImpl(clientId, authorizationUrl, deviceCodeUrl, tokenUrl, immutableCopy(scopes))
    }
}

fun oauthConfig(clientId: String, tokenUrl: String, configure: OAuthConfigBuilder.() -> Unit = {}): OAuthConfig =
    OAuthConfigBuilder(clientId, tokenUrl).apply(configure).build()

sealed interface AuthMethod {
    object ApiKey : AuthMethod
    interface OAuthPkce : AuthMethod { val config: OAuthConfig }
    interface DeviceCode : AuthMethod { val config: OAuthConfig }
    object None : AuthMethod
}

fun oauthPkceAuth(config: OAuthConfig): AuthMethod.OAuthPkce = OAuthPkceImpl(config)
fun deviceCodeAuth(config: OAuthConfig): AuthMethod.DeviceCode = DeviceCodeImpl(config)

interface Credentials {
    val accountId: String get() = ""
    suspend fun accessToken(): String
}

fun credentials(accountId: String = "", tokenProvider: suspend () -> String): Credentials =
    object : Credentials {
        override val accountId: String = accountId
        override suspend fun accessToken(): String = tokenProvider()
    }

interface ToolSupport {
    val supported: Boolean
    val parallel: Boolean?
    val forcedChoice: Boolean?
    val schemaProfile: SchemaProfile?
    val maxTools: Int?
    val maxNameLength: Int?
    val mediaInResults: Boolean?
}

class ToolSupportBuilder(var supported: Boolean = true) {
    var parallel: Boolean? = null
    var forcedChoice: Boolean? = null
    var schemaProfile: SchemaProfile? = null
    var maxTools: Int? = null
    var maxNameLength: Int? = null
    var mediaInResults: Boolean? = null

    fun build(): ToolSupport = ToolSupportImpl(
        supported = supported,
        parallel = parallel,
        forcedChoice = forcedChoice,
        schemaProfile = schemaProfile,
        maxTools = maxTools,
        maxNameLength = maxNameLength,
        mediaInResults = mediaInResults,
    )
}

fun toolSupport(supported: Boolean = true, configure: ToolSupportBuilder.() -> Unit = {}): ToolSupport =
    ToolSupportBuilder(supported).apply(configure).build()

interface ModelInfo {
    val id: String
    val displayName: String
    val contextWindow: Int?
    val maxOutputTokens: Int?
    val reasoningLevels: List<String>?
    val defaultReasoningLevel: String?
    val inputKinds: Set<MediaKind>?
    val outputKinds: Set<MediaKind>?
    val tools: ToolSupport?
    val promptCache: Boolean?
    val structuredOutput: Boolean?
}

class ModelInfoBuilder(val id: String) {
    var displayName: String = id
    var contextWindow: Int? = null
    var maxOutputTokens: Int? = null
    var reasoningLevels: List<String>? = null
    var defaultReasoningLevel: String? = null
    var inputKinds: Set<MediaKind>? = null
    var outputKinds: Set<MediaKind>? = null
    var tools: ToolSupport? = null
    var promptCache: Boolean? = null
    var structuredOutput: Boolean? = null

    fun build(): ModelInfo {
        require(id.isNotBlank() && id.length <= 256) { "Invalid model id" }
        require(displayName.isNotBlank()) { "Invalid model displayName" }
        return ModelInfoImpl(
            id = id,
            displayName = displayName,
            contextWindow = contextWindow,
            maxOutputTokens = maxOutputTokens,
            reasoningLevels = reasoningLevels?.let(::immutableCopy),
            defaultReasoningLevel = defaultReasoningLevel,
            inputKinds = inputKinds?.let { Collections.unmodifiableSet(LinkedHashSet(it)) },
            outputKinds = outputKinds?.let { Collections.unmodifiableSet(LinkedHashSet(it)) },
            tools = tools,
            promptCache = promptCache,
            structuredOutput = structuredOutput,
        )
    }
}

fun modelInfo(id: String, configure: ModelInfoBuilder.() -> Unit = {}): ModelInfo =
    ModelInfoBuilder(id).apply(configure).build()

interface ReplayData {
    val protocol: String
    val model: String
    val payload: String
}

fun replayData(protocol: String, model: String, payload: String): ReplayData =
    ReplayDataImpl(protocol, model, payload)

interface TokenUsage {
    val inputTokens: Long?
    val cacheReadTokens: Long?
    val cacheWriteTokens: Long?
    val outputTokens: Long?
    val reasoningTokens: Long?
}

fun tokenUsage(
    inputTokens: Long? = null,
    cacheReadTokens: Long? = null,
    cacheWriteTokens: Long? = null,
    outputTokens: Long? = null,
    reasoningTokens: Long? = null,
): TokenUsage = TokenUsageImpl(inputTokens, cacheReadTokens, cacheWriteTokens, outputTokens, reasoningTokens)

interface ModelError {
    val code: ModelErrorCode
    val message: String
    val httpStatus: Int?
    val retryAfterMs: Long?
    val param: String?
}

fun modelError(
    code: ModelErrorCode,
    message: String,
    httpStatus: Int? = null,
    retryAfterMs: Long? = null,
    param: String? = null,
): ModelError = ModelErrorImpl(code, message, httpStatus, retryAfterMs, param)

/** Original provider identity. callId stays an independent kernel UUID across durable replay. */
interface CallBinding {
    val provider: String
    val requestId: String
    val responseId: String?
    val index: Int
    val wireId: String?
    val callId: String
}

fun callBinding(provider: String, requestId: String, responseId: String?, index: Int,
    wireId: String?, callId: String): CallBinding =
    CallBindingImpl(provider, requestId, responseId, index, wireId, callId)

private class CallBindingImpl(
    override val provider: String,
    override val requestId: String,
    override val responseId: String?,
    override val index: Int,
    override val wireId: String?,
    override val callId: String,
) : CallBinding

sealed interface ContentPart {
    val replay: ReplayData?

    interface Text : ContentPart { val text: String }
    interface Media : ContentPart { val kind: MediaKind; val blob: BlobRef }
    interface Reasoning : ContentPart { val summary: String? }
    interface ToolCall : ContentPart {
        val callId: String
        val name: String
        val argsJson: String
        val binding: CallBinding? get() = null
    }
    interface ToolResult : ContentPart {
        val binding: CallBinding? get() = null
        val callId: String
        val name: String
        val content: List<ContentPart>
        val isError: Boolean
    }
    interface Opaque : ContentPart
}

fun textPart(text: String, replay: ReplayData? = null): ContentPart.Text =
    TextPartImpl(text, replay)

fun mediaPart(kind: MediaKind, blob: BlobRef, replay: ReplayData? = null): ContentPart.Media =
    MediaPartImpl(kind, blob, replay)

fun reasoningPart(summary: String?, replay: ReplayData? = null): ContentPart.Reasoning =
    ReasoningPartImpl(summary, replay)

fun toolCallPart(callId: String, name: String, argsJson: String, replay: ReplayData? = null): ContentPart.ToolCall =
    ToolCallPartImpl(callId, name, argsJson, replay)

fun toolCallPart(binding: CallBinding, name: String, argsJson: String, replay: ReplayData? = null): ContentPart.ToolCall =
    ToolCallPartImpl(binding.callId, name, argsJson, replay, binding)

fun toolResultPart(binding: CallBinding, name: String, content: List<ContentPart>,
    isError: Boolean = false, replay: ReplayData? = null): ContentPart.ToolResult =
    ToolResultPartImpl(binding.callId, name, immutableCopy(content), isError, replay, binding)

fun toolResultPart(
    callId: String,
    name: String,
    content: List<ContentPart>,
    isError: Boolean = false,
    replay: ReplayData? = null,
): ContentPart.ToolResult = ToolResultPartImpl(callId, name, immutableCopy(content), isError, replay)

fun toolResultPart(
    callId: String,
    name: String,
    text: String,
    isError: Boolean = false,
    replay: ReplayData? = null,
): ContentPart.ToolResult = ToolResultPartImpl(callId, name, listOf(textPart(text)), isError, replay)

fun opaquePart(replay: ReplayData? = null): ContentPart.Opaque =
    OpaquePartImpl(replay)

interface Message {
    val role: Role
    val parts: List<ContentPart>
    val cacheBreakpoint: Boolean get() = false
}

fun message(role: Role, parts: List<ContentPart>, cacheBreakpoint: Boolean = false): Message =
    MessageImpl(role, immutableCopy(parts), cacheBreakpoint)

fun message(role: Role, vararg parts: ContentPart, cacheBreakpoint: Boolean = false): Message =
    MessageImpl(role, immutableCopy(parts.asList()), cacheBreakpoint)

interface ModelTool {
    val name: String
    val description: String
    val inputSchema: JsonObject
}

fun modelTool(name: String, description: String, inputSchema: JsonObject): ModelTool =
    ModelToolImpl(name, description, inputSchema)

sealed interface ToolChoice {
    object Auto : ToolChoice
    object None : ToolChoice
    object Required : ToolChoice
    interface Named : ToolChoice { val name: String }
}

fun namedTool(name: String): ToolChoice.Named = NamedToolChoiceImpl(name)

interface ChatRequest {
    val requestId: String
    val model: String
    val system: String?
    val messages: List<Message>
    val tools: List<ModelTool>
    val toolChoice: ToolChoice
    val parallelToolCalls: Boolean?
    val reasoningLevel: String?
    val maxOutputTokens: Int?
    val temperature: Double?
    val topP: Double?
    val stopSequences: List<String>
    val responseSchema: JsonObject?
    val extraBody: JsonObject
}

class ChatRequestBuilder(val model: String) {
    var requestId: String = UUID.randomUUID().toString()
    var system: String? = null
    var messages: List<Message> = emptyList()
    var tools: List<ModelTool> = emptyList()
    var toolChoice: ToolChoice = ToolChoice.Auto
    var parallelToolCalls: Boolean? = null
    var reasoningLevel: String? = null
    var maxOutputTokens: Int? = null
    var temperature: Double? = null
    var topP: Double? = null
    var stopSequences: List<String> = emptyList()
    var responseSchema: JsonObject? = null
    var extraBody: JsonObject = JsonObject(emptyMap())

    fun build(): ChatRequest {
        require(model.isNotBlank() && requestId.isNotBlank()) { "model and requestId must not be blank" }
        require(maxOutputTokens == null || maxOutputTokens!! > 0) { "maxOutputTokens must be positive" }
        require(temperature == null || (temperature!!.isFinite() && temperature!! in 0.0..2.0)) { "Invalid temperature" }
        require(topP == null || (topP!!.isFinite() && topP!! in 0.0..1.0)) { "Invalid topP" }
        return ChatRequestImpl(
            requestId = requestId,
            model = model,
            system = system,
            messages = immutableCopy(messages),
            tools = immutableCopy(tools),
            toolChoice = toolChoice,
            parallelToolCalls = parallelToolCalls,
            reasoningLevel = reasoningLevel,
            maxOutputTokens = maxOutputTokens,
            temperature = temperature,
            topP = topP,
            stopSequences = immutableCopy(stopSequences),
            responseSchema = responseSchema,
            extraBody = extraBody,
        )
    }
}

fun chatRequest(model: String, configure: ChatRequestBuilder.() -> Unit = {}): ChatRequest =
    ChatRequestBuilder(model).apply(configure).build()

sealed interface ModelEvent {
    interface Started : ModelEvent { val responseId: String?; val model: String? }
    interface TextDelta : ModelEvent { val index: Int; val text: String }
    interface ReasoningDelta : ModelEvent { val index: Int; val text: String }
    interface ToolCallStart : ModelEvent { val index: Int; val wireId: String?; val name: String }
    interface ToolCallDelta : ModelEvent { val index: Int; val argsFragment: String }
    interface MediaPart : ModelEvent { val index: Int; val kind: MediaKind; val blob: BlobRef }
    interface OpaquePart : ModelEvent { val index: Int }
    interface PartEnd : ModelEvent {
        val index: Int
        val replay: ReplayData?
        val complete: Boolean get() = true
    }
    interface Usage : ModelEvent { val usage: TokenUsage }
    interface KeepAlive : ModelEvent
    interface Finished : ModelEvent { val reason: FinishReason; val rawReason: String? }
    interface Failed : ModelEvent { val error: ModelError }
}

/** Factory object for constructing [ModelEvent] instances cleanly. */
object ModelEvents {
    fun started(responseId: String? = null, model: String? = null): ModelEvent =
        StartedEventImpl(responseId, model)

    fun textDelta(index: Int, text: String): ModelEvent =
        TextDeltaEventImpl(index, text)

    fun reasoningDelta(index: Int, text: String): ModelEvent =
        ReasoningDeltaEventImpl(index, text)

    fun toolCallStart(index: Int, wireId: String?, name: String): ModelEvent =
        ToolCallStartEventImpl(index, wireId, name)

    fun toolCallDelta(index: Int, argsFragment: String): ModelEvent =
        ToolCallDeltaEventImpl(index, argsFragment)

    fun mediaPart(index: Int, kind: MediaKind, blob: BlobRef): ModelEvent =
        MediaPartEventImpl(index, kind, blob)

    fun opaquePart(index: Int): ModelEvent =
        OpaquePartEventImpl(index)

    fun partEnd(index: Int, replay: ReplayData? = null, complete: Boolean = true): ModelEvent =
        PartEndEventImpl(index, replay, complete)

    fun usage(usage: TokenUsage): ModelEvent =
        UsageEventImpl(usage)

    fun keepAlive(): ModelEvent = KeepAliveEventImpl

    fun finished(reason: FinishReason, rawReason: String? = null): ModelEvent =
        FinishedEventImpl(reason, rawReason)

    fun failed(error: ModelError): ModelEvent =
        FailedEventImpl(error)
}

/** Ergonomic emitter for streaming [ModelEvent]s inside [modelEventFlow]. */
interface ModelEventEmitter {
    suspend fun emit(event: ModelEvent)
    suspend fun started(responseId: String? = null, model: String? = null) = emit(ModelEvents.started(responseId, model))
    suspend fun textDelta(index: Int, text: String) = emit(ModelEvents.textDelta(index, text))
    suspend fun reasoningDelta(index: Int, text: String) = emit(ModelEvents.reasoningDelta(index, text))
    suspend fun toolCallStart(index: Int, wireId: String?, name: String) = emit(ModelEvents.toolCallStart(index, wireId, name))
    suspend fun toolCallDelta(index: Int, argsFragment: String) = emit(ModelEvents.toolCallDelta(index, argsFragment))
    suspend fun mediaPart(index: Int, kind: MediaKind, blob: BlobRef) = emit(ModelEvents.mediaPart(index, kind, blob))
    suspend fun opaquePart(index: Int) = emit(ModelEvents.opaquePart(index))
    suspend fun partEnd(index: Int, replay: ReplayData? = null, complete: Boolean = true) = emit(ModelEvents.partEnd(index, replay, complete))
    suspend fun usage(usage: TokenUsage) = emit(ModelEvents.usage(usage))
    suspend fun keepAlive() = emit(ModelEvents.keepAlive())
    suspend fun finished(reason: FinishReason, rawReason: String? = null) = emit(ModelEvents.finished(reason, rawReason))
    suspend fun failed(error: ModelError) = emit(ModelEvents.failed(error))
}

fun modelEventFlow(block: suspend ModelEventEmitter.() -> Unit): Flow<ModelEvent> = flow {
    val emitter = object : ModelEventEmitter {
        override suspend fun emit(event: ModelEvent) = this@flow.emit(event)
    }
    emitter.block()
}

internal fun <T> immutableCopy(values: List<T>): List<T> = Collections.unmodifiableList(ArrayList(values))

private class OAuthConfigImpl(
    override val clientId: String,
    override val authorizationUrl: String?,
    override val deviceCodeUrl: String?,
    override val tokenUrl: String,
    override val scopes: List<String>,
) : OAuthConfig

private class OAuthPkceImpl(override val config: OAuthConfig) : AuthMethod.OAuthPkce
private class DeviceCodeImpl(override val config: OAuthConfig) : AuthMethod.DeviceCode

private class ToolSupportImpl(
    override val supported: Boolean,
    override val parallel: Boolean?,
    override val forcedChoice: Boolean?,
    override val schemaProfile: SchemaProfile?,
    override val maxTools: Int?,
    override val maxNameLength: Int?,
    override val mediaInResults: Boolean?,
) : ToolSupport

private class ModelInfoImpl(
    override val id: String,
    override val displayName: String,
    override val contextWindow: Int?,
    override val maxOutputTokens: Int?,
    override val reasoningLevels: List<String>?,
    override val defaultReasoningLevel: String?,
    override val inputKinds: Set<MediaKind>?,
    override val outputKinds: Set<MediaKind>?,
    override val tools: ToolSupport?,
    override val promptCache: Boolean?,
    override val structuredOutput: Boolean?,
) : ModelInfo

private class ReplayDataImpl(
    override val protocol: String,
    override val model: String,
    override val payload: String,
) : ReplayData {
    override fun equals(other: Any?): Boolean =
        other is ReplayData && protocol == other.protocol && model == other.model && payload == other.payload
    override fun hashCode(): Int = 31 * (31 * protocol.hashCode() + model.hashCode()) + payload.hashCode()
}

private class TokenUsageImpl(
    override val inputTokens: Long?,
    override val cacheReadTokens: Long?,
    override val cacheWriteTokens: Long?,
    override val outputTokens: Long?,
    override val reasoningTokens: Long?,
) : TokenUsage

private class ModelErrorImpl(
    override val code: ModelErrorCode,
    override val message: String,
    override val httpStatus: Int?,
    override val retryAfterMs: Long?,
    override val param: String?,
) : ModelError

private class TextPartImpl(override val text: String, override val replay: ReplayData?) : ContentPart.Text
private class MediaPartImpl(override val kind: MediaKind, override val blob: BlobRef, override val replay: ReplayData?) : ContentPart.Media
private class ReasoningPartImpl(override val summary: String?, override val replay: ReplayData?) : ContentPart.Reasoning
private class ToolCallPartImpl(override val callId: String, override val name: String, override val argsJson: String, override val replay: ReplayData?, override val binding: CallBinding? = null) : ContentPart.ToolCall
private class ToolResultPartImpl(
    override val callId: String,
    override val name: String,
    override val content: List<ContentPart>,
    override val isError: Boolean,
    override val replay: ReplayData?,
    override val binding: CallBinding? = null,
) : ContentPart.ToolResult
private class OpaquePartImpl(override val replay: ReplayData?) : ContentPart.Opaque

private class MessageImpl(
    override val role: Role,
    override val parts: List<ContentPart>,
    override val cacheBreakpoint: Boolean,
) : Message

private class ModelToolImpl(
    override val name: String,
    override val description: String,
    override val inputSchema: JsonObject,
) : ModelTool

private class NamedToolChoiceImpl(override val name: String) : ToolChoice.Named

private class ChatRequestImpl(
    override val requestId: String,
    override val model: String,
    override val system: String?,
    override val messages: List<Message>,
    override val tools: List<ModelTool>,
    override val toolChoice: ToolChoice,
    override val parallelToolCalls: Boolean?,
    override val reasoningLevel: String?,
    override val maxOutputTokens: Int?,
    override val temperature: Double?,
    override val topP: Double?,
    override val stopSequences: List<String>,
    override val responseSchema: JsonObject?,
    override val extraBody: JsonObject,
) : ChatRequest

private class StartedEventImpl(override val responseId: String?, override val model: String?) : ModelEvent.Started
private class TextDeltaEventImpl(override val index: Int, override val text: String) : ModelEvent.TextDelta
private class ReasoningDeltaEventImpl(override val index: Int, override val text: String) : ModelEvent.ReasoningDelta
private class ToolCallStartEventImpl(override val index: Int, override val wireId: String?, override val name: String) : ModelEvent.ToolCallStart
private class ToolCallDeltaEventImpl(override val index: Int, override val argsFragment: String) : ModelEvent.ToolCallDelta
private class MediaPartEventImpl(override val index: Int, override val kind: MediaKind, override val blob: BlobRef) : ModelEvent.MediaPart
private class OpaquePartEventImpl(override val index: Int) : ModelEvent.OpaquePart
private class PartEndEventImpl(override val index: Int, override val replay: ReplayData?, override val complete: Boolean) : ModelEvent.PartEnd
private class UsageEventImpl(override val usage: TokenUsage) : ModelEvent.Usage
private object KeepAliveEventImpl : ModelEvent.KeepAlive
private class FinishedEventImpl(override val reason: FinishReason, override val rawReason: String?) : ModelEvent.Finished
private class FailedEventImpl(override val error: ModelError) : ModelEvent.Failed
