package io.github.bytejuno.thetacore.agent.provider

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.util.Locale

/**
 * Shared validation, formatting, deep merge, and thinking-key filtering for provider-level
 * and model-level custom request body JSON objects.
 *
 * Preserves Theta's fail-closed codec invariant: codecs still reject reserved top-level keys,
 * and this filter lets editors and snapshot assembly validate & merge safely before encoding.
 */
object CustomBodyFilter {
    const val MAX_JSON_BYTES = 16 * 1024

    val THINKING_OVERRIDE_KEYS: Set<String> = setOf(
        "thinking",
        "thinking_budget",
        "thinking_level",
        "thinking_summaries",
        "reasoning",
        "reasoning_effort",
        "reasoning_budget",
        "reasoning_max_tokens",
        "enable_thinking",
    )

    private val OPENAI_CHAT_RESERVED = setOf(
        "model", "messages", "tools", "tool_choice", "parallel_tool_calls",
        "stream", "stream_options", "max_tokens", "max_completion_tokens",
        "reasoning_effort", "temperature", "top_p", "stop", "response_format",
        "n", "functions", "function_call",
    )

    private val OPENAI_RESPONSES_RESERVED = setOf(
        "model", "input", "instructions", "tools", "tool_choice", "parallel_tool_calls",
        "stream", "store", "include", "reasoning", "max_output_tokens",
        "temperature", "top_p", "text", "previous_response_id", "conversation",
        "background", "truncation",
    )

    private val ANTHROPIC_RESERVED = setOf(
        "model", "messages", "system", "tools", "tool_choice", "stream",
        "max_tokens", "thinking", "output_config", "temperature", "top_p",
        "stop_sequences",
    )

    private val GEMINI_RESERVED = setOf(
        "model", "contents", "systemInstruction", "tools", "toolConfig",
        "generationConfig", "system_instruction", "tool_config", "generation_config",
    )

    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    sealed interface InvalidReason {
        data object TooLarge : InvalidReason
        data object InvalidJson : InvalidReason
        data object NotJsonObject : InvalidReason
        data object BlankKey : InvalidReason
        data class ReservedKey(val key: String) : InvalidReason
    }

    sealed interface ParseResult {
        data class Valid(val value: JsonObject, val hasThinkingKeys: Boolean) : ParseResult
        data class Invalid(val reason: InvalidReason) : ParseResult
    }

    fun reservedKeysForProtocol(protocol: String?, reasoningField: String? = null): Set<String> {
        val base = when (protocol) {
            "openai-chat" -> OPENAI_CHAT_RESERVED
            "openai-responses" -> OPENAI_RESPONSES_RESERVED
            "anthropic" -> ANTHROPIC_RESERVED
            "gemini" -> GEMINI_RESERVED
            else -> OPENAI_CHAT_RESERVED
        }
        return if (protocol == "openai-chat" && !reasoningField.isNullOrBlank()) base + reasoningField else base
    }

    fun parseJsonObject(
        raw: String?,
        protocol: String? = null,
        reasoningField: String? = null,
    ): ParseResult {
        if (raw == null) return ParseResult.Valid(JsonObject(emptyMap()), hasThinkingKeys = false)
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_JSON_BYTES) {
            return ParseResult.Invalid(InvalidReason.TooLarge)
        }
        if (raw.isBlank()) return ParseResult.Valid(JsonObject(emptyMap()), hasThinkingKeys = false)
        val parsed = try {
            Json.parseToJsonElement(raw)
        } catch (_: IllegalArgumentException) {
            return ParseResult.Invalid(InvalidReason.InvalidJson)
        }
        val obj = parsed as? JsonObject ?: return ParseResult.Invalid(InvalidReason.NotJsonObject)
        if (obj.keys.any { it.isBlank() }) return ParseResult.Invalid(InvalidReason.BlankKey)
        if (protocol != null) {
            val reserved = reservedKeysForProtocol(protocol, reasoningField)
            val hit = obj.keys.firstOrNull { it in reserved }
            if (hit != null) return ParseResult.Invalid(InvalidReason.ReservedKey(hit))
        }
        return ParseResult.Valid(obj, hasThinkingKeys = containsThinkingKeys(obj))
    }

    fun formatJsonObject(raw: String?): String? {
        if (raw.isNullOrBlank()) return ""
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        return prettyJson.encodeToString(JsonObject.serializer(), obj)
    }

    /** Deep-merges [providerBody] with [modelBody]; nested objects merge recursively and [modelBody] wins on conflicts. */
    fun mergeCustomBodies(providerBody: JsonObject, modelBody: JsonObject): JsonObject {
        if (providerBody.isEmpty()) return modelBody
        if (modelBody.isEmpty()) return providerBody
        return buildJsonObject {
            for ((k, v) in providerBody) {
                val override = modelBody[k]
                if (override == null) {
                    put(k, v)
                } else if (v is JsonObject && override is JsonObject) {
                    put(k, mergeCustomBodies(v, override))
                } else {
                    put(k, override)
                }
            }
            for ((k, v) in modelBody) {
                if (k !in providerBody) put(k, v)
            }
        }
    }

    fun normalizedKey(key: String): String =
        key.trim().lowercase(Locale.ROOT).replace('-', '_')

    fun containsThinkingKeys(element: JsonElement): Boolean = when (element) {
        is JsonObject -> element.entries.any { (k, v) ->
            normalizedKey(k) in THINKING_OVERRIDE_KEYS || containsThinkingKeys(v)
        }
        is JsonArray -> element.any(::containsThinkingKeys)
        else -> false
    }

    /** Recursively removes vendor thinking override keys when reasoning is explicitly disabled. */
    fun stripThinkingKeys(body: JsonObject): JsonObject {
        if (body.isEmpty() || !containsThinkingKeys(body)) return body
        return buildJsonObject {
            for ((k, v) in body) {
                if (normalizedKey(k) in THINKING_OVERRIDE_KEYS) continue
                put(k, stripElement(v))
            }
        }
    }

    private fun stripElement(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> stripThinkingKeys(element)
        is JsonArray -> JsonArray(element.map(::stripElement))
        else -> element
    }
}
