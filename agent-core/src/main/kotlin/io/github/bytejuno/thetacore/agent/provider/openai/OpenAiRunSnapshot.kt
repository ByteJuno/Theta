package io.github.bytejuno.thetacore.agent.provider.openai

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.agent.transport.ModelTransport
import io.github.bytejuno.thetacore.agent.transport.OkHttpModelTransport
import io.github.bytejuno.thetacore.agent.transport.ModelAuthentication
import io.github.bytejuno.thetacore.agent.transport.validateCustomHeaders
import io.github.bytejuno.thetacore.agent.transport.validateAnthropicVersion
import io.github.bytejuno.thetacore.agent.provider.anthropic.*
import io.github.bytejuno.thetacore.agent.provider.gemini.*
import java.util.Collections
import kotlinx.serialization.json.JsonObject

const val MAX_SYSTEM_PROMPT_CHARS = 32_000

/** Model settings. Credentials are held separately; toString never exposes configuration. */
class OpenAiProviderSettings(
    val providerId: String,
    val baseUrl: String,
    val model: String,
    val parameters: OpenAiParameters = OpenAiParameters(),
    val compat: OpenAiChatConfig.Compat = OpenAiChatConfig.Compat(),
    systemPrompt: String? = null,
    reasoningLevels: List<String>? = null,
    val extraBody: JsonObject = JsonObject(emptyMap()),
) {
    val systemPrompt: String? = systemPrompt?.trim()?.takeIf { it.isNotEmpty() }
    val reasoningLevels: List<String>? = reasoningLevels?.let { Collections.unmodifiableList(ArrayList(it)) }

    init {
        require(providerId.matches(Regex("[A-Za-z0-9._-]{1,128}"))) { "Invalid provider identifier" }
        require(model.isNotBlank() && model.length <= 256) { "Invalid model name" }
        require(baseUrl.length <= 4096) { "Invalid provider URL" }
        require(this.reasoningLevels == null || (this.reasoningLevels.size <= 16 &&
            this.reasoningLevels.distinct().size == this.reasoningLevels.size &&
            this.reasoningLevels.all { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) })) { "Invalid reasoning levels" }
        require(this.systemPrompt == null || this.systemPrompt.length <= MAX_SYSTEM_PROMPT_CHARS) {
            "Invalid system prompt length"
        }
        adapterConfig()
    }
    fun adapterConfig() = OpenAiChatConfig(providerId, baseUrl, setOf(model), compat)
    override fun toString() = "OpenAiProviderSettings([configuration])"
}

class OpenAiParameters(
    val maxOutputTokens: Int? = null,
    val temperature: Double? = null,
    val topP: Double? = null,
    val reasoningLevel: String? = null,
    val parallelToolCalls: Boolean? = null,
    stopSequences: List<String> = emptyList(),
) {
    val stopSequences: List<String> = Collections.unmodifiableList(ArrayList(stopSequences))
    init {
        require(maxOutputTokens == null || maxOutputTokens > 0) { "Invalid output limit" }
        require(temperature == null || (temperature.isFinite() && temperature in 0.0..2.0)) { "Invalid temperature" }
        require(topP == null || (topP.isFinite() && topP in 0.0..1.0)) { "Invalid top-p" }
        require(reasoningLevel == null || reasoningLevel.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid reasoning level" }
        require(this.stopSequences.size <= 16 && this.stopSequences.all { it.length <= 4096 }) { "Invalid stop sequences" }
    }
    internal fun applyTo(builder: ChatRequestBuilder) = with(builder) {
        maxOutputTokens = this@OpenAiParameters.maxOutputTokens
        temperature = this@OpenAiParameters.temperature
        topP = this@OpenAiParameters.topP
        reasoningLevel = this@OpenAiParameters.reasoningLevel
        parallelToolCalls = this@OpenAiParameters.parallelToolCalls
        stopSequences = this@OpenAiParameters.stopSequences
    }
    override fun toString() = "OpenAiParameters([configuration])"
}

/** Fixed in memory at admission, never serialized into history, journals or invocation records. */
class ApiKeyCredentials(private val token: String) : Credentials {
    init { require(validApiKey(token)) { "Invalid API key" } }
    override suspend fun accessToken(): String = token
    override fun toString() = "ApiKeyCredentials([REDACTED])"
}

/** Explicit unauthenticated mode for local endpoints; never inferred from a blank password field. */
object NoAuthCredentials : Credentials {
    override suspend fun accessToken(): String = ""
    override fun toString() = "NoAuthCredentials"
}

/** Bearer tokens must be nonempty printable ASCII with no whitespace/header injection. */
fun validApiKey(token: String): Boolean = token.length in 1..16384 && token.all { it in '!'..'~' }

/** One snapshot per NEW run. Pass target() and request() to AgentRunLoop, never re-read a store
 * inside a running loop. Updates/deletion affect future snapshots only. Adapters still request
 * Credentials on every attempt (2.12), rather than caching them in the provider. */
class OpenAiRunSnapshot(
    settings: OpenAiProviderSettings,
    private val credentials: Credentials,
    val protocol: String = "openai-chat",
    val imageSnapshot: OpenAiRunSnapshot? = null,
    private val onReasoningUnsupported: () -> Unit = {},
    private val customProvider: ((MediaContentReader?) -> ModelProvider)? = null,
    private val customByteEstimator: ((ChatRequest) -> Long)? = null,
    customHeaders: Map<String, String> = emptyMap(),
    anthropicVersion: String? = null,
    val contextWindowTokens: Long? = null,
    private val onContextWindowDetected: (Int) -> Unit = {},
    val modelDisplayName: String = settings.model,
) {
    val customHeaders: Map<String, String> = validateCustomHeaders(customHeaders)
    val anthropicVersion: String? = validateAnthropicVersion(anthropicVersion)
    private val requestedSettings = settings
    val settings: OpenAiProviderSettings = settings.resolveReasoning()
    val reasoningAdjustment: ReasoningLevelAdjustment? = settings.parameters.reasoningLevel
        ?.takeIf { it != this.settings.parameters.reasoningLevel }
        ?.let { ReasoningLevelAdjustment(it, this.settings.parameters.reasoningLevel) }
    constructor(settings: OpenAiProviderSettings, credentials: ApiKeyCredentials) : this(settings, credentials as Credentials)

    init {
        require(protocol in setOf("openai-chat", "openai-responses", "anthropic", "gemini") ||
            (protocol == "plugin" && customProvider != null)) { "Protocol is not enabled" }
    }

    fun withImageSnapshot(image: OpenAiRunSnapshot?) = OpenAiRunSnapshot(
        requestedSettings, credentials, protocol, image, onReasoningUnsupported, customProvider, customByteEstimator,
        customHeaders, anthropicVersion, contextWindowTokens, onContextWindowDetected, modelDisplayName,
    )
    fun withReasoningCapabilityRecorder(record: () -> Unit) = OpenAiRunSnapshot(
        requestedSettings, credentials, protocol, imageSnapshot, record, customProvider, customByteEstimator,
        customHeaders, anthropicVersion, contextWindowTokens, onContextWindowDetected, modelDisplayName,
    )
    fun withContextWindowRecorder(record: (Int) -> Unit) = OpenAiRunSnapshot(
        requestedSettings, credentials, protocol, imageSnapshot, onReasoningUnsupported, customProvider, customByteEstimator,
        customHeaders, anthropicVersion, contextWindowTokens, record, modelDisplayName,
    )
    fun recordUnsupportedReasoning() = onReasoningUnsupported()
    fun recordDetectedContextWindow(tokens: Int) = onContextWindowDetected(tokens)

    fun target(
        transport: ModelTransport = OkHttpModelTransport(when (protocol) {
            "anthropic" -> ModelAuthentication.ANTHROPIC
            "gemini" -> ModelAuthentication.GEMINI
            else -> ModelAuthentication.BEARER
        }, customHeaders, anthropicVersion),
        mediaReader: MediaContentReader? = null,
    ): ModelTarget = customProvider?.let { factory ->
        ModelTarget(settings.providerId, factory(mediaReader), credentials)
    } ?: when (protocol) {
        "openai-chat" -> ModelTarget(settings.providerId, OpenAiChatProvider(settings.adapterConfig(), transport, mediaReader), credentials)
        "openai-responses" -> ModelTarget(settings.providerId, OpenAiResponsesProvider(responsesConfig(), transport, mediaReader), credentials)
        "anthropic" -> ModelTarget(settings.providerId, AnthropicProvider(anthropicConfig(), transport, mediaReader), credentials)
        "gemini" -> ModelTarget(settings.providerId, GeminiProvider(geminiConfig(), transport, mediaReader), credentials)
        else -> error("Protocol is not enabled")
    }

    internal fun responsesConfig() = OpenAiResponsesConfig(settings.providerId, settings.baseUrl, setOf(settings.model),
        schemaProfile = settings.compat.schemaProfile, supportsImageInput = settings.compat.supportsImageInput)
    private fun geminiConfig() = GeminiConfig(settings.providerId, settings.baseUrl, setOf(settings.model))
    private fun anthropicConfig() = AnthropicConfig(settings.providerId, settings.baseUrl, setOf(settings.model))

    /** Use the same wire representation for admission and submission, including opaque replay. */
    fun requestByteEstimator(mediaReader: MediaContentReader? = null): (ChatRequest) -> Long = customByteEstimator ?: when (protocol) {
        "openai-chat" -> OpenAiChatCodec(settings.adapterConfig(), mediaReader)::estimateRequestBytes
        "openai-responses" -> OpenAiResponsesCodec(responsesConfig(), mediaReader)::estimateRequestBytes
        "anthropic" -> AnthropicCodec(anthropicConfig(), mediaReader)::estimateRequestBytes
        "gemini" -> GeminiCodec(geminiConfig(), mediaReader)::estimateRequestBytes
        "plugin" -> ::estimatePluginRequestBytes
        else -> error("Protocol is not enabled")
    }

    fun request(configure: ChatRequestBuilder.() -> Unit = {}): ChatRequest = chatRequest(settings.model) {
        settings.systemPrompt?.let { system = it }
        if (settings.extraBody.isNotEmpty()) extraBody = settings.extraBody
        configure()
        settings.parameters.applyTo(this)
    }
    override fun toString() = "OpenAiRunSnapshot([configuration], [REDACTED])"
}

private fun estimatePluginRequestBytes(request: ChatRequest): Long {
    var total = 256L + request.model.length + (request.system?.length ?: 0)
    request.tools.forEach { t -> total += 64L + t.name.length + t.description.length + t.inputSchema.toString().length }
    request.messages.forEach { m ->
        total += 32L
        m.parts.forEach { part ->
            total += when (part) {
                is ContentPart.Text -> part.text.length.toLong()
                is ContentPart.Opaque -> 0L
                is ContentPart.Reasoning -> (part.summary?.length ?: 0).toLong()
                is ContentPart.ToolCall -> part.name.length.toLong() + part.argsJson.length.toLong() + 64L
                is ContentPart.ToolResult -> part.text.length.toLong() + 64L
                is ContentPart.Media -> part.blob.sizeBytes
            }
            part.replay?.let { total += it.payload.length.toLong() }
        }
    }
    return total
}
