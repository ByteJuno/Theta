package io.github.bytejuno.thetacore.chat

import kotlinx.serialization.json.*

/** Prefer the actionable error message over a structured transport envelope. */
internal fun toolFailureSummary(text: String): String? {
    fun message(value: JsonElement): String? = when (value) {
        is JsonObject -> sequenceOf("message", "error", "detail", "reason", "text")
            .mapNotNull { value[it]?.let(::message) }.firstOrNull()
        is JsonPrimitive -> value.contentOrNull?.takeIf { value.isString && it.isNotBlank() }
        else -> null
    }
    val raw = text.trim().removePrefix("[structured JSON]").trim()
    val structured = runCatching { message(Json.parseToJsonElement(raw)) }.getOrNull()
    return (structured ?: raw).lineSequence().map(String::trim)
        .firstOrNull { it.isNotBlank() && it !in setOf("{", "}", "[", "]", "[structured JSON]") }
        ?.take(240)
}

