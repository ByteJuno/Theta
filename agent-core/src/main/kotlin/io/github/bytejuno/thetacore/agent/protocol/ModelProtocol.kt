package io.github.bytejuno.thetacore.agent.protocol

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import java.util.Collections
import java.util.UUID

/** Experimental host protocol, NOT the plugin SDK ABI. No tool execution lives here. */
interface ModelProvider {
    /** Non-secret endpoint/translation revision for persisted context. Empty means the host's
     * ModelTarget.id must uniquely version those settings. Never include authentication material. */
    fun contextConfigurationKey(): String = ""
    fun executionMode(request: ChatRequest): ModelExecutionMode = ModelExecutionMode.MAY_EXECUTE_SERVER_TOOLS
    /** Suspendable admission boundary for adapters which must isolate external callbacks. */
    suspend fun resolveExecutionMode(request: ChatRequest): ModelExecutionMode = executionMode(request)
    fun canReplay(data: ReplayData, targetModel: String): Boolean = false
    fun canReplayMessage(message: Message, targetModel: String): Boolean =
        message.parts.all { part ->
            part.replay?.let { canReplay(it, targetModel) } != false &&
                (part !is ContentPart.ToolResult || part.content.all { child ->
                    child.replay?.let { canReplay(it, targetModel) } != false
                })
        }
    /** Request-wide replay constraints, such as IDs reused across assistant turns. Pure: no I/O. */
    fun canReplayMessages(messages: List<Message>, targetModel: String): Boolean =
        messages.all { canReplayMessage(it, targetModel) }
    /** Suspendable request-wide admission for adapters which isolate external replay callbacks. */
    suspend fun resolveReplayCompatibility(messages: List<Message>, targetModel: String): Boolean =
        canReplayMessages(messages, targetModel)
    /** True when this provider/model permits sending user media of [kind]. Default true per PROTOCOL 2.2. */
    fun supportsMediaInput(kind: MediaKind, model: String): Boolean = true
    /** Tool-result media is independent of user image input; unknown adapters use text placeholders. */
    fun supportsToolResultMedia(kind: MediaKind, model: String): Boolean = false
    /** Project tool attachments before admission, replay or summary; original history is retained. */
    fun prepareToolMedia(request: ChatRequest): ChatRequest =
        toolMediaRequest(request) { supportsToolResultMedia(it, request.model) }
    /** Pure request-local admission view matching the adapter's outgoing tool catalog. The host
     * snapshots it before submission and persists rejected calls with their original definitions. */
    fun toolNamesForExecution(request: ChatRequest): Set<String> = request.tools.map { it.name }.toSet()
    fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent>
}

/** An empty token selects no authentication for adapters that support it. API key credential
 * implementations must reject empty keys instead of silently selecting no authentication. */
fun interface Credentials { suspend fun accessToken(): String }
enum class ModelExecutionMode { GENERATION_ONLY, MAY_EXECUTE_SERVER_TOOLS }
enum class Role { USER, ASSISTANT, TOOL }
enum class MediaKind { IMAGE, AUDIO, DOCUMENT, VIDEO }
enum class FinishReason { STOP, TOOL_CALLS, LENGTH, CONTEXT_EXCEEDED, PAUSED, REFUSAL, CONTENT_FILTER, OTHER }
enum class ModelErrorCode {
    AUTH, RATE_LIMIT, QUOTA, OVERLOADED, SERVER, NETWORK, TIMEOUT, CONTEXT_TOO_LONG,
    UNSUPPORTED_PARAMETER, INVALID_REQUEST, MODEL_NOT_FOUND, CONTENT_BLOCKED, PROTOCOL, UNKNOWN
}

interface ModelError {
    val code: ModelErrorCode
    val message: String
    val httpStatus: Int?
    val retryAfterMs: Long?
    val param: String?
    /** Secret-scrubbed, bounded diagnostic detail safe to display to users. */
    val detail: String? get() = null
}
fun modelError(code: ModelErrorCode, message: String, httpStatus: Int? = null,
               retryAfterMs: Long? = null, param: String? = null, detail: String? = null): ModelError =
    ErrorValue(code, message, httpStatus, retryAfterMs, param, detail)
private data class ErrorValue(override val code: ModelErrorCode, override val message: String,
    override val httpStatus: Int?, override val retryAfterMs: Long?, override val param: String?,
    override val detail: String? = null) : ModelError

interface TokenUsage {
    val inputTokens: Long?
    val cacheReadTokens: Long?
    val cacheWriteTokens: Long?
    val outputTokens: Long?
    val reasoningTokens: Long?
}
fun tokenUsage(inputTokens: Long? = null, cacheReadTokens: Long? = null, cacheWriteTokens: Long? = null,
               outputTokens: Long? = null, reasoningTokens: Long? = null): TokenUsage =
    UsageValue(inputTokens, cacheReadTokens, cacheWriteTokens, outputTokens, reasoningTokens)
private data class UsageValue(override val inputTokens: Long?, override val cacheReadTokens: Long?,
    override val cacheWriteTokens: Long?, override val outputTokens: Long?, override val reasoningTokens: Long?) : TokenUsage

interface ReplayData { val protocol: String; val model: String; val payload: String }
fun replayData(protocol: String, model: String, payload: String): ReplayData = ReplayValue(protocol, model, payload)
private data class ReplayValue(override val protocol: String, override val model: String,
    override val payload: String) : ReplayData

/** Persist this entire tuple with the call, never use wireId as a global identity. */
interface CallBinding {
    val provider: String; val requestId: String; val responseId: String?
    val index: Int; val wireId: String?; val callId: String
}
fun callBinding(provider: String, requestId: String, responseId: String?, index: Int,
                wireId: String?, callId: String = UUID.randomUUID().toString()): CallBinding {
    require(callId != wireId) { "Internal callId must not reuse wireId" }
    UUID.fromString(callId)
    return BindingValue(provider, requestId, responseId, index, wireId, callId)
}
private data class BindingValue(override val provider: String, override val requestId: String,
    override val responseId: String?, override val index: Int, override val wireId: String?,
    override val callId: String) : CallBinding

interface BlobRef {
    val id: String
    val mimeType: String
    val sizeBytes: Long
}
private val BLOB_ID_REGEX = Regex("[A-Za-z0-9._-]{1,128}")
fun blobRef(id: String, mimeType: String, sizeBytes: Long): BlobRef {
    require(BLOB_ID_REGEX.matches(id)) { "Invalid media blob identifier" }
    require(mimeType.isNotBlank() && mimeType.length <= 128 && mimeType.none { it < ' ' || it.isISOControl() }) {
        "Invalid media MIME type"
    }
    require(sizeBytes > 0L) { "Media size must be positive" }
    return MediaBlobValue(id, mimeType, sizeBytes)
}
private data class MediaBlobValue(
    override val id: String,
    override val mimeType: String,
    override val sizeBytes: Long,
) : BlobRef

/** Read-only session-scoped media reader used on demand when encoding outbound multimodal requests. */
fun interface MediaContentReader {
    fun read(blob: BlobRef): ByteArray?
    /** Null means readable. Implementations may return a bounded, non-secret storage reason. */
    fun unavailableReason(blob: BlobRef): String? {
        val bytes = read(blob) ?: return "unavailable: missing or quarantined"
        return if (bytes.size.toLong() == blob.sizeBytes) null else "unavailable: size mismatch"
    }
}

sealed interface ContentPart {
    val replay: ReplayData?
    interface Text : ContentPart { val text: String }
    interface Media : ContentPart { val kind: MediaKind; val blob: BlobRef }
    interface Opaque : ContentPart
    interface Reasoning : ContentPart { val summary: String? }
    interface ToolCall : ContentPart { val binding: CallBinding; val name: String; val argsJson: String }
    interface ToolResult : ContentPart {
        val callId: String; val text: String; val isError: Boolean
        val content: List<ContentPart> get() = listOf(textPart(text))
    }
}
fun textPart(text: String, replay: ReplayData? = null): ContentPart.Text = TextValue(text, replay)
internal fun maxMediaBytes(kind: MediaKind): Long =
    if (kind == MediaKind.IMAGE) io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits.BYTES.toLong()
    else 16L * 1024 * 1024

internal fun requireMediaSize(kind: MediaKind, sizeBytes: Long) {
    require(sizeBytes in 1L..maxMediaBytes(kind)) { "Invalid history media size" }
}

fun mediaPart(kind: MediaKind, blob: BlobRef, replay: ReplayData? = null): ContentPart.Media {
    requireMediaSize(kind, blob.sizeBytes)
    return MediaValue(kind, blobRef(blob.id, blob.mimeType, blob.sizeBytes), replay)
}
fun opaquePart(replay: ReplayData? = null): ContentPart.Opaque = OpaqueValue(replay)
private data class OpaqueValue(override val replay: ReplayData?) : ContentPart.Opaque
fun reasoningPart(summary: String?, replay: ReplayData?): ContentPart.Reasoning = ReasoningValue(summary, replay)
fun toolCallPart(binding: CallBinding, name: String, argsJson: String, replay: ReplayData? = null): ContentPart.ToolCall = CallValue(binding, name, argsJson, replay)
fun toolResultPart(callId: String, text: String, isError: Boolean = false): ContentPart.ToolResult = ResultValue(callId, text, isError)
fun toolResultPart(callId: String, content: List<ContentPart>, isError: Boolean = false): ContentPart.ToolResult {
    require(content.all { it is ContentPart.Text || it is ContentPart.Media })
    val copy = frozen(content.map { when (it) {
        is ContentPart.Text -> textPart(it.text, it.replay)
        is ContentPart.Media -> mediaPart(it.kind, it.blob, it.replay)
        else -> error("Unsupported tool result content")
    } })
    return ResultValue(callId, copy.filterIsInstance<ContentPart.Text>().joinToString("\n") { it.text }, isError, content = copy)
}
private data class TextValue(override val text: String, override val replay: ReplayData?) : ContentPart.Text
private data class MediaValue(override val kind: MediaKind, override val blob: BlobRef, override val replay: ReplayData?) : ContentPart.Media
private data class ReasoningValue(override val summary: String?, override val replay: ReplayData?) : ContentPart.Reasoning
private data class CallValue(override val binding: CallBinding, override val name: String,
    override val argsJson: String, override val replay: ReplayData? = null) : ContentPart.ToolCall
private data class ResultValue(override val callId: String, override val text: String,
    override val isError: Boolean, override val replay: ReplayData? = null,
    override val content: List<ContentPart> = listOf(textPart(text))) : ContentPart.ToolResult

interface Message {
    val role: Role; val parts: List<ContentPart>
    /** Request-view hint only. Adapters without explicit prompt caching ignore it. */
    val cacheBreakpoint: Boolean get() = false
    /** Host-originated continuation, not a human utterance. Never inferred from message text. */
    val taskEventId: String? get() = null
}
fun message(role: Role, vararg parts: ContentPart, cacheBreakpoint: Boolean = false, taskEventId: String? = null): Message {
    require(taskEventId == null || (role == Role.USER && taskEventId.isNotBlank() && parts.singleOrNull() is ContentPart.Text))
    return MessageValue(role, frozen(parts.toList()), cacheBreakpoint, taskEventId)
}
private data class MessageValue(override val role: Role, override val parts: List<ContentPart>,
    override val cacheBreakpoint: Boolean, override val taskEventId: String?) : Message
interface ModelTool { val name: String; val description: String; val inputSchema: JsonObject }
fun modelTool(name: String, description: String, inputSchema: JsonObject): ModelTool = ToolValue(name, description, inputSchema)
private data class ToolValue(override val name: String, override val description: String,
    override val inputSchema: JsonObject) : ModelTool
sealed interface ToolChoice {
    data object Auto : ToolChoice
    data object None : ToolChoice
    data object Required : ToolChoice
    interface Named : ToolChoice { val name: String }
}
fun namedTool(name: String): ToolChoice.Named = NamedValue(name)
private data class NamedValue(override val name: String) : ToolChoice.Named

interface ChatRequest {
    val requestId: String; val model: String; val system: String?
    val messages: List<Message>; val tools: List<ModelTool>; val toolChoice: ToolChoice
    val parallelToolCalls: Boolean?; val reasoningLevel: String?; val maxOutputTokens: Int?
    val temperature: Double?; val topP: Double?; val stopSequences: List<String>
    val responseSchema: JsonObject?; val extraBody: JsonObject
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
    internal fun build(): ChatRequest {
        require(model.isNotBlank() && requestId.isNotBlank())
        require(maxOutputTokens == null || maxOutputTokens!! > 0)
        require(temperature == null || (temperature!!.isFinite() && temperature!! in 0.0..2.0))
        require(topP == null || (topP!!.isFinite() && topP!! in 0.0..1.0))
        return RequestValue(requestId, model, system, frozen(messages.map { message(it.role, *it.parts.toTypedArray(), cacheBreakpoint = it.cacheBreakpoint, taskEventId = it.taskEventId) }),
            frozen(tools.sortedBy { it.name }), toolChoice, parallelToolCalls, reasoningLevel,
            maxOutputTokens, temperature, topP, frozen(stopSequences), responseSchema, extraBody)
    }
}
fun chatRequest(model: String, configure: ChatRequestBuilder.() -> Unit = {}): ChatRequest =
    ChatRequestBuilder(model).apply(configure).build()
private data class RequestValue(override val requestId: String, override val model: String,
    override val system: String?, override val messages: List<Message>, override val tools: List<ModelTool>,
    override val toolChoice: ToolChoice, override val parallelToolCalls: Boolean?, override val reasoningLevel: String?,
    override val maxOutputTokens: Int?, override val temperature: Double?, override val topP: Double?,
    override val stopSequences: List<String>, override val responseSchema: JsonObject?, override val extraBody: JsonObject) : ChatRequest
internal fun <T> frozen(values: List<T>): List<T> = Collections.unmodifiableList(ArrayList(values))

/** Constructors are factory functions; concrete event representations stay private. */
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
        /** Closing a part does not imply a native tool call completed, even with valid JSON arguments. */
        val complete: Boolean get() = true
    }
    interface Usage : ModelEvent { val usage: TokenUsage }
    interface KeepAlive : ModelEvent
    interface Finished : ModelEvent { val reason: FinishReason; val rawReason: String? }
    interface Failed : ModelEvent { val error: ModelError }
}
object Events {
    fun started(responseId: String?, model: String?): ModelEvent = Start(responseId, model)
    fun text(index: Int, text: String): ModelEvent = Text(index, text)
    fun reasoning(index: Int, text: String): ModelEvent = Reasoning(index, text)
    fun toolStart(index: Int, wireId: String?, name: String): ModelEvent = ToolStart(index, wireId, name)
    fun toolDelta(index: Int, fragment: String): ModelEvent = ToolDelta(index, fragment)
    fun media(index: Int, kind: MediaKind, blob: BlobRef): ModelEvent =
        Media(index, kind, blobRef(blob.id, blob.mimeType, blob.sizeBytes))
    fun opaque(index: Int): ModelEvent = Opaque(index)
    private data class Opaque(override val index: Int) : ModelEvent.OpaquePart
    fun end(index: Int, replay: ReplayData? = null, complete: Boolean = true): ModelEvent = End(index, replay, complete)
    internal fun toolEnd(index: Int, complete: Boolean): ModelEvent = End(index, null, complete)
    fun usage(usage: TokenUsage): ModelEvent = Usage(usage)
    fun keepAlive(): ModelEvent = Heartbeat
    fun finished(reason: FinishReason, rawReason: String? = null): ModelEvent = Finish(reason, rawReason)
    fun failed(error: ModelError): ModelEvent = Failure(error)
    private data class Start(override val responseId: String?, override val model: String?) : ModelEvent.Started
    private data class Text(override val index: Int, override val text: String) : ModelEvent.TextDelta
    private data class Reasoning(override val index: Int, override val text: String) : ModelEvent.ReasoningDelta
    private data class ToolStart(override val index: Int, override val wireId: String?, override val name: String) : ModelEvent.ToolCallStart
    private data class ToolDelta(override val index: Int, override val argsFragment: String) : ModelEvent.ToolCallDelta
    private data class Media(override val index: Int, override val kind: MediaKind, override val blob: BlobRef) : ModelEvent.MediaPart
    private data class End(override val index: Int, override val replay: ReplayData?,
        override val complete: Boolean = true) : ModelEvent.PartEnd
    private data class Usage(override val usage: TokenUsage) : ModelEvent.Usage
    private data object Heartbeat : ModelEvent.KeepAlive
    private data class Finish(override val reason: FinishReason, override val rawReason: String?) : ModelEvent.Finished
    private data class Failure(override val error: ModelError) : ModelEvent.Failed
}
