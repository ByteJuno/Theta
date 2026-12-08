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
        ?: raw.lineSequence().map(String::trim).filter { it.startsWith("{") }
            .mapNotNull { line -> runCatching { message(Json.parseToJsonElement(line)) }.getOrNull() }
            .firstOrNull()
    val summary = structured
        ?: raw.lineSequence().map(String::trim).mapNotNull { line ->
            listOf("error:", "message:", "reason:", "detail:")
                .firstOrNull { line.startsWith(it, ignoreCase = true) }
                ?.let { line.substringAfter(':').trim().takeIf(String::isNotBlank) }
        }.firstOrNull()
        ?: Regex(""""(?:message|error|detail|reason)"\s*:\s*"((?:[^"\\]|\\.)+)"""")
            .findAll(raw).map { it.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\") }
            .firstOrNull(String::isNotBlank)
    return (summary ?: raw).lineSequence().map(String::trim)
        .firstOrNull { it.isNotBlank() && it !in setOf("{", "}", "[", "]", "[structured JSON]") }
        ?.take(240)
}

