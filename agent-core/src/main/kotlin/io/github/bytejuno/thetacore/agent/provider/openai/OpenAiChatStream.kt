package io.github.bytejuno.thetacore.agent.provider.openai

import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.serialization.json.*

internal class OpenAiChatStream(private val config: OpenAiChatConfig, private val request: ChatRequest,
                                private val codec: OpenAiChatCodec) : OpenAiEventStream {
    private class Tool(val part: Int, var wireId: String?, var name: String) { var started = false }
    private val tools = linkedMapOf<Int, Tool>()
    private var nextPart = 0
    private var textIndex: Int? = null
    // Reasoning is coalesced per part, but a part never outgrows the replay budget:
    // its opaque payload is carried by a single PartEnd event.
    private val reasoningParts = linkedMapOf<Int, StringBuilder>()
    private var reasoningIndex: Int? = null
    private val reasoningFragmentUnits = codec.reasoningFragmentUnits(request.model)
    private var started = false
    private var responseId: String? = null
    private var responseModel: String? = null
    private var reason: String? = null
    private var done = false

    override suspend fun frame(event: String?, data: String?, heartbeat: Boolean, emit: suspend (ModelEvent) -> Unit) {
        val keepAlive = heartbeat || event in setOf("ping", "heartbeat", "keepalive")
        // A heartbeat after the terminal is connection noise, anything else may be a second answer.
        if (done) { protocol(keepAlive, "SSE frame after terminal"); return }
        if (keepAlive) { emit(Events.keepAlive()); return }
        if (event == "error" && data == null) throw ProtocolException("Empty stream error")
        if (data == null) return
        if (data == "[DONE]") {
            protocol(reason != null, "DONE without finish_reason")
            protocol(tools.values.all { it.started }, "Incomplete tool name")
            for (index in 0 until nextPart) {
                val replay = if (index in reasoningParts && config.compat.replayReasoning)
                    codec.replay(request.model, reasoningParts.getValue(index).toString()) else null
                emit(Events.end(index, replay))
            }
            emit(Events.finished(mapReason(reason!!), reason))
            done = true
            return
        }
        val root = Json.parseToJsonElement(data) as? JsonObject ?: throw ProtocolException("Chunk must be an object")
        val streamError = root["error"]?.takeUnless { it == JsonNull }
        if (event == "error" || streamError != null) {
            val error = streamError as? JsonObject ?: root
            emit(Events.failed(decodeError(error, null, null))); done = true; return
        }
        val id = root.string("id")
        val model = root.string("model")
        if (!started) {
            started = true; responseId = id; responseModel = model
            emit(Events.started(id, model))
        } else {
            protocol(id == null || id == responseId, "Response ID changed")
            protocol(model == null || model == responseModel, "Response model changed")
        }
        val choices = root["choices"] as? JsonArray ?: throw ProtocolException("Missing choices")
        protocol(choices.size <= 1, "Multiple choices unsupported")
        val finished = reason
        if (choices.isNotEmpty() && finished != null) {
            checkTrailingChoice(choices.single(), finished, root["usage"] is JsonObject)
        } else if (choices.isNotEmpty()) {
            val choice = choices.single().jsonObject
            protocol(choice["index"]?.jsonPrimitive?.intOrNull == 0, "Choice index must be zero")
            // Some compatible servers send an explicit null delta on the finish frame.
            val delta = when (val value = choice["delta"]) {
                is JsonObject -> value
                JsonNull -> {
                    protocol(!choice.string("finish_reason").isNullOrBlank(), "Missing delta")
                    JsonObject(emptyMap())
                }
                else -> throw ProtocolException("Missing delta")
            }
            protocol(delta["function_call"].let { it == null || it == JsonNull }, "Legacy function_call unsupported")
            delta.string("role")?.let { protocol(it == "assistant", "Unexpected response role") }
            delta.string("content")?.takeIf { it.isNotEmpty() }?.let { text ->
                val index = textIndex ?: nextPart++.also { textIndex = it }
                eventFragments(text).forEach { emit(Events.text(index, it)) }
            }
            config.compat.reasoningField?.let { field -> delta.string(field)?.takeIf { it.isNotEmpty() }?.let { text ->
                eventFragments(text, reasoningFragmentUnits).forEach { fragment ->
                    val index = reasoningPartFor(fragment)
                    reasoningParts.getValue(index).append(fragment)
                    emit(Events.reasoning(index, fragment))
                }
            } }
            // Refusal text is visible but not eligible for history replay.
            delta.string("refusal")?.takeIf { it.isNotEmpty() }?.let { text ->
                refused = true
                val index = textIndex ?: nextPart++.also { textIndex = it }
                eventFragments(text).forEach { emit(Events.text(index, it)) }
            }
            delta["tool_calls"]?.takeUnless { it == JsonNull }?.jsonArray?.forEach { element ->
                val call = element.jsonObject
                val wireIndex = call["index"]?.jsonPrimitive?.intOrNull ?: throw ProtocolException("Missing tool index")
                protocol(wireIndex >= 0, "Negative tool index")
                call.string("type")?.let { protocol(it == "function", "Non-function tool unsupported") }
                val function = call["function"] as? JsonObject ?: throw ProtocolException("Missing function")
                // Empty placeholders on continuation chunks are not identity changes.
                val name = function.string("name")?.takeUnless { it.isEmpty() && tools[wireIndex]?.started == true }
                val wireId = call.string("id")?.takeUnless { it.isEmpty() && tools[wireIndex]?.started == true }
                val tool = tools.getOrPut(wireIndex) {
                    protocol(wireIndex == tools.size, "Tool indices must be introduced in order")
                    Tool(nextPart++, wireId, name ?: "")
                }
                if (tool.started) {
                    protocol(name == null || name == tool.name, "Tool name changed")
                    protocol(wireId == null || wireId == tool.wireId, "Tool ID changed")
                } else {
                    if (name != null) tool.name = name
                    if (wireId != null) tool.wireId = wireId
                    // Chat function name and id are metadata, not argument deltas. Require a complete name.
                    protocol(tool.name.matches(Regex("[A-Za-z0-9_-]{1,64}")), "Missing or invalid tool name")
                    emit(Events.toolStart(tool.part, tool.wireId, tool.name)); tool.started = true
                }
                function.string("arguments")?.let { args -> eventFragments(args).forEach { emit(Events.toolDelta(tool.part, it)) } }
            }
            choice.string("finish_reason")?.let { reason = it }
        }
        root["usage"]?.takeUnless { it == JsonNull }?.let { element ->
            val usage = element.jsonObject
            fun count(obj: JsonObject?, key: String): Long? {
                val raw = obj?.get(key)?.takeUnless { it == JsonNull } ?: return null
                val n = (raw as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                protocol(n != null && n >= 0, "Invalid usage count")
                return n
            }
            emit(Events.usage(tokenUsage(
                inputTokens = count(usage, "prompt_tokens"),
                outputTokens = count(usage, "completion_tokens"),
                cacheReadTokens = count(usage["prompt_tokens_details"] as? JsonObject, "cached_tokens"),
                reasoningTokens = count(usage["completion_tokens_details"] as? JsonObject, "reasoning_tokens"),
            )))
        }
    }
    // Some gateways repeat the finish marker or send empty placeholders independently of usage.
    // Never forward a second delta. Only fixed classifications may reach the copyable error detail.
    private fun checkTrailingChoice(raw: JsonElement, finished: String, usage: Boolean) {
        fun reject(kind: String): Nothing = throw ProtocolException("Choice after finish_reason: $kind")
        val choice = raw as? JsonObject ?: reject("invalid choice")
        if (choice["index"] != JsonPrimitive(0)) reject("invalid index")
        val repeated = choice["finish_reason"]?.takeUnless { it == JsonNull }
        if (repeated != null && repeated != JsonPrimitive(finished)) reject("conflicting finish_reason")
        for ((field, value) in choice) when (field) {
            "index", "finish_reason", "delta" -> Unit
            else -> if (value != JsonNull) reject("unexpected choice field")
        }
        val delta = choice["delta"]
        if (delta == null || delta == JsonNull) {
            if (!usage && repeated == null) reject("missing delta")
            return
        }
        if (delta !is JsonObject) reject("invalid delta")
        for ((field, value) in delta) {
            if (value == JsonNull) continue
            when (field) {
                "tool_calls", "function_call" -> reject("tool call")
                "content" -> if (value != JsonPrimitive("")) reject("content")
                "refusal" -> if (value != JsonPrimitive("")) reject("refusal")
                "role" -> reject("role")
                else -> {
                    if (field != "reasoning" && field != "reasoning_content" && field != config.compat.reasoningField) {
                        reject("unexpected delta field")
                    }
                    if (value != JsonPrimitive("")) reject("reasoning")
                }
            }
        }
    }
    private fun reasoningPartFor(fragment: String): Int {
        // Only the newest part can continue, so reasoning split by text or tools keeps its order.
        val open = reasoningIndex?.takeIf { it == nextPart - 1 }
        if (open != null && reasoningParts.getValue(open).length + fragment.length <= reasoningFragmentUnits) return open
        return nextPart++.also { reasoningIndex = it; reasoningParts[it] = StringBuilder() }
    }
    private var refused = false
    private fun mapReason(value: String): FinishReason = if (refused) FinishReason.REFUSAL else when (value) {
        "stop" -> FinishReason.STOP
        "tool_calls" -> FinishReason.TOOL_CALLS
        "length" -> FinishReason.LENGTH
        "context_exceeded" -> FinishReason.CONTEXT_EXCEEDED
        "content_filter" -> FinishReason.CONTENT_FILTER
        else -> FinishReason.OTHER
    }
    override fun endOfInput() { protocol(done, "EOF without DONE or stream error") }
}

internal fun decodeError(error: JsonObject?, status: Int?, retryAfterMs: Long?): ModelError {
    val rawCode = error?.get("code")?.let { (it as? JsonPrimitive)?.contentOrNull }
    val rawType = error?.get("type")?.let { (it as? JsonPrimitive)?.contentOrNull }
    val rawMessage = error?.get("message")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    val explicitParam = error?.get("param")?.let { (it as? JsonPrimitive)?.contentOrNull }?.take(256)
    val inferredParam = explicitParam ?: if (status == 400 && rawMessage.isNotBlank()) {
        inferUnsupportedParam(rawMessage)
    } else null
    val code = when (rawCode) {
        "insufficient_quota", "insufficient_balance", "billing_hard_limit_reached" -> ModelErrorCode.QUOTA
        "context_length_exceeded" -> ModelErrorCode.CONTEXT_TOO_LONG
        "unsupported_parameter", "unknown_parameter" -> ModelErrorCode.UNSUPPORTED_PARAMETER
        "model_not_found" -> ModelErrorCode.MODEL_NOT_FOUND
        "content_filter", "content_policy_violation" -> ModelErrorCode.CONTENT_BLOCKED
        else -> when {
            status == 400 && isContextTooLongMessage(rawMessage) -> ModelErrorCode.CONTEXT_TOO_LONG
            status == 400 && inferredParam != null && isUnsupportedParameterMessage(rawMessage) -> ModelErrorCode.UNSUPPORTED_PARAMETER
            status in setOf(402, 429) && isQuotaMessage(rawMessage) -> ModelErrorCode.QUOTA
            status == 402 -> ModelErrorCode.QUOTA
            status == 401 || status == 403 -> ModelErrorCode.AUTH
            status == 404 -> ModelErrorCode.MODEL_NOT_FOUND
            status == 408 || status == 504 -> ModelErrorCode.TIMEOUT
            status == 429 -> ModelErrorCode.RATE_LIMIT
            status == 503 || status == 529 -> ModelErrorCode.OVERLOADED
            status in 500..599 -> ModelErrorCode.SERVER
            status in 400..499 -> ModelErrorCode.INVALID_REQUEST
            // In-stream errors have no HTTP status to classify by.
            status == null -> when (rawCode ?: rawType) {
                "rate_limit_exceeded" -> ModelErrorCode.RATE_LIMIT
                "server_error" -> ModelErrorCode.SERVER
                "overloaded_error" -> ModelErrorCode.OVERLOADED
                else -> ModelErrorCode.UNKNOWN
            }
            else -> ModelErrorCode.UNKNOWN
        }
    }
    // Preserve only a strictly sanitized, bounded diagnostic summary (secrets scrubbed in openAiEventFlow).
    val detail = composeProviderErrorDetail(error, status)
    return modelError(code, "OpenAI Chat request failed", status, retryAfterMs, inferredParam, detail)
}

private val INFERABLE_ERROR_PARAMETERS = listOf(
    "parallel_tool_calls", "reasoning_effort", "max_completion_tokens", "max_output_tokens",
    "response_format", "stream_options", "cache_control", "temperature", "top_p", "max_tokens", "stop",
)

private fun isContextTooLongMessage(message: String): Boolean =
    Regex("(?i)(context[_ ]?length|maximum context|too many tokens|prompt is too long|input.*exceed.*limit)").containsMatchIn(message)

private fun isQuotaMessage(message: String): Boolean =
    Regex("(?i)(insufficient[_ ]?(quota|balance|credit|funds)|quota exceeded|billing|credit balance)").containsMatchIn(message)

private fun isUnsupportedParameterMessage(message: String): Boolean =
    Regex("(?i)(unsupported|not supported|unknown parameter|unrecognized request argument|not allowed|invalid parameter|does not support)").containsMatchIn(message)

private fun inferUnsupportedParam(message: String): String? {
    if (!isUnsupportedParameterMessage(message)) return null
    return INFERABLE_ERROR_PARAMETERS.firstOrNull { param ->
        Regex("(?i)(?:['\"`]|\\b)$param(?:['\"`]|\\b)").containsMatchIn(message)
    }
}
