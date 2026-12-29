package io.github.bytejuno.thetacore.agent.provider.openai

import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.provider.gemini.VertexEndpoint
import io.github.bytejuno.thetacore.agent.transport.ModelAuthentication
import io.github.bytejuno.thetacore.agent.transport.modelAuthentication
import io.github.bytejuno.thetacore.agent.transport.validateCustomHeaders
import io.github.bytejuno.thetacore.agent.transport.validateAnthropicVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import okhttp3.*
import java.io.IOException
import java.io.InterruptedIOException
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Read-only model discovery entry. Metadata fields are null when omitted or invalid. */
data class DiscoveredModel(
    val id: String,
    val displayName: String? = null,
    val contextWindow: Int? = null,
    val maxOutputTokens: Int? = null,
    val supportsImageInput: Boolean? = null,
    val reasoningLevels: List<String>? = null,
)

/** Only fixed categories escape this boundary; no response, URL, key or cause is retained. */
class ModelsRequestException(val failure: Failure) : Exception(failure.name) {
    enum class Failure { INVALID_SETTINGS, HTTP, TIMEOUT, NETWORK, INVALID_RESPONSE, TOO_LARGE }
}

/** Explicit read-only discovery. Never changes settings or invokes a model/tool. */
class OpenAiModelsClient internal constructor(client: OkHttpClient, private val authentication: ModelAuthentication = ModelAuthentication.BEARER) {
    constructor() : this(OkHttpClient())
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()

    suspend fun fetch(baseUrl: String, credentials: Credentials): List<String> =
        fetch(baseUrl, credentials, emptyMap(), null)

    suspend fun fetch(baseUrl: String, credentials: Credentials,
        customHeaders: Map<String, String> = emptyMap(), anthropicVersion: String? = null): List<String> =
        fetchCatalog(baseUrl, credentials, customHeaders, anthropicVersion).map { it.id }

    suspend fun fetchCatalog(baseUrl: String, credentials: Credentials): List<DiscoveredModel> =
        fetchCatalog(baseUrl, credentials, emptyMap(), null)

    suspend fun fetchCatalog(baseUrl: String, credentials: Credentials,
        customHeaders: Map<String, String> = emptyMap(), anthropicVersion: String? = null): List<DiscoveredModel> {
        try {
            if (baseUrl.length > 4096) fail(ModelsRequestException.Failure.INVALID_SETTINGS)
            if (authentication == ModelAuthentication.GEMINI && VertexEndpoint.parse(baseUrl) != null)
                fail(ModelsRequestException.Failure.INVALID_SETTINGS)
            // Reuse the exact provider URL validation and path normalization, without requiring a model.
            val chat = try { OpenAiChatConfig("models", baseUrl).endpoint }
                catch (_: IllegalArgumentException) { fail(ModelsRequestException.Failure.INVALID_SETTINGS) }
            val endpoint = chat.newBuilder().removePathSegment(chat.pathSize - 1)
                .removePathSegment(chat.pathSize - 2).addPathSegment("models").build()
            val token = credentials.accessToken()
            if (authentication != ModelAuthentication.BEARER && token.isEmpty()) fail(ModelsRequestException.Failure.INVALID_SETTINGS)
            if (token.isNotEmpty() && !validApiKey(token)) fail(ModelsRequestException.Failure.INVALID_SETTINGS)
            val builder = Request.Builder().url(endpoint).get().header("Accept", "application/json")
            validateCustomHeaders(customHeaders).forEach { (name, value) -> builder.header(name, value) }
            builder.modelAuthentication(token, authentication, validateAnthropicVersion(anthropicVersion))
            val request = builder.build()
            // OkHttp cannot deliver its timeout callback until a blocking DNS lookup returns.
            // Bound the caller's wait independently; cancellation also cancels the underlying call.
            return withTimeoutOrNull(30_000) {
                val models = TreeMap<String, DiscoveredModel>(); val cursors = mutableSetOf<String>()
                var next = request
                while (true) {
                    val page = read(next)
                    for (entry in page.models) {
                        val existing = models[entry.id]
                        models[entry.id] = if (existing == null) entry else mergeModel(existing, entry)
                    }
                    if (models.size > MAX_MODELS) fail(ModelsRequestException.Failure.TOO_LARGE)
                    val cursor = page.cursor ?: break
                    if (cursors.size >= 32 || !cursors.add(cursor)) fail(ModelsRequestException.Failure.INVALID_RESPONSE)
                    next = request.newBuilder().url(endpoint.newBuilder().addQueryParameter(if (authentication == ModelAuthentication.GEMINI) "pageToken" else "after_id", cursor).build()).build()
                }
                models.values.toList()
            }
                ?: fail(ModelsRequestException.Failure.TIMEOUT)
        } catch (error: CancellationException) { throw error }
        catch (error: ModelsRequestException) { throw error }
        catch (_: Exception) { fail(ModelsRequestException.Failure.INVALID_SETTINGS) }
    }

    private data class Page(val models: List<DiscoveredModel>, val cursor: String?)
    private suspend fun read(request: Request): Page = suspendCancellableCoroutine { continuation ->
        // OkHttp can follow up 503 Retry-After:0 even when connection retries are disabled.
        val exchanged = AtomicBoolean()
        val call = client.newBuilder().addNetworkInterceptor { chain ->
            if (!exchanged.compareAndSet(false, true)) throw IOException("Model list follow-up blocked")
            chain.proceed(chain.request())
        }.build().newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(ModelsRequestException(if (e is InterruptedIOException)
                    ModelsRequestException.Failure.TIMEOUT else ModelsRequestException.Failure.NETWORK))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val models = response.use {
                        if (!it.isSuccessful) fail(ModelsRequestException.Failure.HTTP)
                        if (it.body.contentLength() > MAX_RESPONSE_BYTES) fail(ModelsRequestException.Failure.TOO_LARGE)
                        // request() reads at most the cap plus one byte, including chunked responses.
                        val source = it.body.source()
                        if (source.request(MAX_RESPONSE_BYTES + 1L)) fail(ModelsRequestException.Failure.TOO_LARGE)
                        parse(source.readUtf8())
                    }
                    continuation.resume(models)
                } catch (error: Exception) {
                    val failure = when (error) {
                        is ModelsRequestException -> error
                        is InterruptedIOException -> ModelsRequestException(ModelsRequestException.Failure.TIMEOUT)
                        is IOException -> ModelsRequestException(ModelsRequestException.Failure.NETWORK)
                        else -> ModelsRequestException(ModelsRequestException.Failure.INVALID_RESPONSE)
                    }
                    continuation.resumeWithException(failure)
                }
            }
        })
    }

    private fun parse(text: String): Page {
        // Bound parser nesting as well as bytes before constructing the JSON tree.
        var depth = 0; var quoted = false; var escaped = false
        for (c in text) {
            if (quoted) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{', '[' -> { depth++; if (depth > 32) fail(ModelsRequestException.Failure.INVALID_RESPONSE) }
                '}', ']' -> depth--
            }
        }
        val root = Json.parseToJsonElement(text) as? JsonObject ?: fail(ModelsRequestException.Failure.INVALID_RESPONSE)
        val data = root[if (authentication == ModelAuthentication.GEMINI) "models" else "data"] as? JsonArray
            ?: fail(ModelsRequestException.Failure.INVALID_RESPONSE)
        val result = TreeMap<String, DiscoveredModel>()
        for (entry in data) {
            val obj = entry as? JsonObject ?: continue
            if (authentication == ModelAuthentication.GEMINI &&
                (obj["supportedGenerationMethods"] as? JsonArray)?.contains(JsonPrimitive("generateContent")) != true) continue
            val id = obj[if (authentication == ModelAuthentication.GEMINI) "name" else "id"] as? JsonPrimitive ?: continue
            if (!id.isString) continue
            val value = id.content.trim().let { if (authentication == ModelAuthentication.GEMINI) it.removePrefix("models/") else it }
            if (value.isEmpty()) continue
            if (value.length > 256 || value.any { it.isISOControl() }) fail(ModelsRequestException.Failure.INVALID_RESPONSE)
            val discovered = DiscoveredModel(
                id = value,
                displayName = extractDisplayName(obj, value),
                contextWindow = extractContextWindow(obj),
                maxOutputTokens = extractMaxOutputTokens(obj),
                supportsImageInput = extractSupportsImageInput(obj),
                reasoningLevels = extractReasoningLevels(obj),
            )
            val existing = result[value]
            result[value] = if (existing == null) discovered else mergeModel(existing, discovered)
            if (result.size > MAX_MODELS) fail(ModelsRequestException.Failure.TOO_LARGE)
        }
        var cursor: String? = null
        if (authentication == ModelAuthentication.GEMINI && root["nextPageToken"] != null) {
            val next = root["nextPageToken"] as? JsonPrimitive ?: fail(ModelsRequestException.Failure.INVALID_RESPONSE)
            if (!next.isString || next.content.length > 2048 || next.content.any { it.isISOControl() }) fail(ModelsRequestException.Failure.INVALID_RESPONSE)
            cursor = next.content.takeIf { it.isNotBlank() }
        }
        if (authentication == ModelAuthentication.ANTHROPIC && root["has_more"] != null) {
            val more = root["has_more"] as? JsonPrimitive ?: fail(ModelsRequestException.Failure.INVALID_RESPONSE)
            if (more.isString || more.booleanOrNull == null) fail(ModelsRequestException.Failure.INVALID_RESPONSE)
            if (more.boolean) {
                val last = root["last_id"] as? JsonPrimitive ?: fail(ModelsRequestException.Failure.INVALID_RESPONSE)
                if (!last.isString || last.content.isBlank() || last.content.length > 256 || last.content.any { it.isISOControl() })
                    fail(ModelsRequestException.Failure.INVALID_RESPONSE)
                cursor = last.content
            }
        }
        return Page(result.values.toList(), cursor)
    }

    private fun mergeModel(first: DiscoveredModel, second: DiscoveredModel) = DiscoveredModel(
        id = first.id,
        displayName = first.displayName ?: second.displayName,
        contextWindow = first.contextWindow ?: second.contextWindow,
        maxOutputTokens = first.maxOutputTokens ?: second.maxOutputTokens,
        supportsImageInput = first.supportsImageInput ?: second.supportsImageInput,
        reasoningLevels = first.reasoningLevels ?: second.reasoningLevels,
    )

    private fun JsonObject.boundedInt(range: LongRange, vararg names: String): Int? {
        for (name in names) {
            val primitive = this[name] as? JsonPrimitive ?: continue
            if (primitive.booleanOrNull != null && !primitive.isString) continue
            val value = if (primitive.isString) primitive.content.trim().toLongOrNull() else primitive.longOrNull
            if (value != null && value in range) return value.toInt()
        }
        return null
    }

    private fun extractContextWindow(obj: JsonObject): Int? {
        val range = 1_024L..10_000_000L
        obj.boundedInt(
            range,
            "inputTokenLimit", "input_token_limit", "max_input_tokens", "maxInputTokens",
            "context_window", "contextWindow", "context_length", "contextLength",
            "context_limit", "contextLimit", "max_context_tokens", "maxContextTokens",
            "max_context_length", "maxContextLength", "max_model_len", "maxModelLen",
        )?.let { return it }
        (obj["top_provider"] as? JsonObject)?.boundedInt(range, "context_length", "context_window")?.let { return it }
        (obj["limits"] as? JsonObject)?.boundedInt(range, "context_window", "context_length", "max_input_tokens", "input")?.let { return it }
        (obj["limit"] as? JsonObject)?.boundedInt(range, "context", "input")?.let { return it }
        return null
    }

    private fun extractMaxOutputTokens(obj: JsonObject): Int? {
        val range = 1L..1_000_000L
        obj.boundedInt(
            range,
            "outputTokenLimit", "output_token_limit", "max_output_tokens", "maxOutputTokens",
            "max_completion_tokens", "maxCompletionTokens", "max_tokens", "maxTokens",
        )?.let { return it }
        (obj["top_provider"] as? JsonObject)?.boundedInt(range, "max_completion_tokens", "max_output_tokens")?.let { return it }
        (obj["limits"] as? JsonObject)?.boundedInt(range, "output", "max_output_tokens")?.let { return it }
        (obj["limit"] as? JsonObject)?.boundedInt(range, "output", "max_output_tokens")?.let { return it }
        return null
    }

    private fun extractDisplayName(obj: JsonObject, id: String): String? {
        val keys = if (authentication == ModelAuthentication.GEMINI) {
            arrayOf("display_name", "displayName")
        } else {
            arrayOf("display_name", "displayName", "name")
        }
        for (key in keys) {
            val primitive = obj[key] as? JsonPrimitive ?: continue
            if (!primitive.isString) continue
            val candidate = primitive.content.trim()
            if (candidate.isNotEmpty() && candidate != id && candidate.length <= 120 && candidate.none { it.isISOControl() }) {
                return candidate
            }
        }
        return null
    }

    private fun extractSupportsImageInput(obj: JsonObject): Boolean? {
        val imageCap = (obj["capabilities"] as? JsonObject)?.get("image_input") as? JsonObject
        (imageCap?.get("supported") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.let { return it }
        val modalityArrays = sequenceOf(
            (obj["architecture"] as? JsonObject)?.get("input_modalities") as? JsonArray,
            obj["input_modalities"] as? JsonArray,
            obj["inputModalities"] as? JsonArray,
        )
        for (array in modalityArrays) {
            if (array.isNullOrEmpty()) continue
            val modalities = array.mapNotNull { item ->
                (item as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase()
            }
            if (modalities.isNotEmpty()) return "image" in modalities
        }
        for (key in arrayOf("vision", "supports_image_in", "supports_vision", "attachment")) {
            val primitive = obj[key] as? JsonPrimitive ?: continue
            if (!primitive.isString) primitive.booleanOrNull?.let { return it }
        }
        return null
    }

    private fun extractReasoningLevels(obj: JsonObject): List<String>? {
        val candidates = sequenceOf(
            obj["reasoning_efforts"] as? JsonArray,
            obj["reasoningEfforts"] as? JsonArray,
            obj["reasoning_levels"] as? JsonArray,
            obj["reasoningLevels"] as? JsonArray,
            (obj["capabilities"] as? JsonObject)?.get("reasoning_efforts") as? JsonArray,
            (obj["capabilities"] as? JsonObject)?.get("reasoning_levels") as? JsonArray,
        )
        val validRegex = Regex("[A-Za-z0-9_-]{1,64}")
        for (array in candidates) {
            if (array.isNullOrEmpty()) continue
            val parsed = array.mapNotNull { item ->
                (item as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase()
                    ?.takeIf { validRegex.matches(it) }
            }.distinct().take(16)
            if (parsed.isNotEmpty()) return parsed
        }
        return null
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 512 * 1024
        const val MAX_MODELS = 2048
        private fun fail(failure: ModelsRequestException.Failure): Nothing = throw ModelsRequestException(failure)
    }
}
