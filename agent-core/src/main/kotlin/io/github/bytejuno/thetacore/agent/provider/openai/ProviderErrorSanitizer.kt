package io.github.bytejuno.thetacore.agent.provider.openai

import io.github.bytejuno.thetacore.agent.protocol.ModelErrorCode
import io.github.bytejuno.thetacore.agent.protocol.ProtocolException
import kotlinx.serialization.json.*
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.CharacterCodingException
import javax.net.ssl.SSLException

private const val MAX_ERROR_DETAIL_CHARS = 240
private val WHITESPACE_RUN = Regex("\\s+")
private val HTML_TITLE = Regex("(?is)<title[^>]*>(.*?)</title>")
private val HTML_TAGS = Regex("<[^>]+>")
private val PEM_BLOCK = Regex("(?s)-----BEGIN [A-Z0-9 ]+-----.*?-----END [A-Z0-9 ]+-----|-----BEGIN [A-Z0-9 ]+-----.*$")
private val AUTH_SCHEME = Regex("(?i)\\b(?:bearer|basic|token)\\s+[^\\s,;\"'\\]}]+")
private val CREDENTIAL_ASSIGNMENT = Regex("(?i)\\b(api[_-]?key|x-api-key|access[_-]?token|refresh[_-]?token|authorization|secret|password|passwd|cookie)\\s*[:=]\\s*[^\\s,;\"'\\]}]+")
private val KNOWN_SECRET_TOKEN = Regex("(?:\\b(?:sk-|gh[pousr]_|github_pat_|AIza|ant-|sess-)[A-Za-z0-9._-]+|\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)?)")
private val URL_WITH_QUERY_OR_CRED = Regex("(?i)https?://(?:[^\\s/@]+@)?([^\\s/?#]+)(/[^\\s?#]*)?(\\?[^\\s#]*)?")
private val LONG_OPAQUE_BLOB = Regex("[A-Za-z0-9+/=_-]{64,}")
private val BIDI_OR_CONTROL = Regex("[\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069\\u200E\\u200F]")
private val SAFE_CODE_IDENTIFIER = Regex("[A-Za-z0-9._:-]{1,64}")

/**
 * Extracts a normalized error JSON object from diverse provider/gateway HTTP error bodies:
 * OpenAI/Anthropic/DeepSeek `{"error": {...}}`, string `{"error": "..."}`,
 * Gemini `[{"error": {...}}]`, FastAPI/vLLM/OneAPI `{"detail": ...}` / `{"message": "..."}`,
 * or HTML/plain-text reverse-proxy error pages.
 */
internal fun extractProviderErrorObject(body: String): JsonObject? {
    val trimmed = body.trim()
    if (trimmed.isEmpty()) return null
    val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
    if (parsed != null) {
        val candidate = when (parsed) {
            is JsonObject -> parsed
            is JsonArray -> parsed.firstOrNull { it is JsonObject }?.jsonObject
            else -> null
        }
        if (candidate != null) {
            when (val errorField = candidate["error"]) {
                is JsonObject -> return errorField
                is JsonPrimitive -> if (errorField.isString && errorField.content.isNotBlank()) {
                    return buildJsonObject {
                        put("message", errorField.content)
                        candidate["code"]?.takeIf { it is JsonPrimitive }?.let { put("code", it) }
                        candidate["type"]?.takeIf { it is JsonPrimitive }?.let { put("type", it) }
                    }
                }
                else -> Unit
            }
            val directMessage = extractDirectMessage(candidate)
            if (!directMessage.isNullOrBlank()) {
                return buildJsonObject {
                    put("message", directMessage)
                    candidate["code"]?.takeIf { it is JsonPrimitive }?.let { put("code", it) }
                    candidate["type"]?.takeIf { it is JsonPrimitive }?.let { put("type", it) }
                    candidate["status"]?.takeIf { it is JsonPrimitive }?.let { put("status", it) }
                }
            }
            return candidate
        }
    }
    val plain = extractPlainTextError(trimmed) ?: return null
    return buildJsonObject { put("message", plain) }
}

private fun extractDirectMessage(obj: JsonObject): String? {
    for (key in listOf("message", "msg", "error_description", "reason")) {
        val value = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (!value.isNullOrEmpty()) return value
    }
    return when (val detail = obj["detail"]) {
        is JsonPrimitive -> detail.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        is JsonArray -> detail.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.takeIf { it.isString }?.content?.trim()
                is JsonObject -> (item["msg"] as? JsonPrimitive)?.contentOrNull
                    ?: (item["message"] as? JsonPrimitive)?.contentOrNull
                else -> null
            }
        }.filter { it.isNotEmpty() }.joinToString("; ").takeIf { it.isNotEmpty() }
        is JsonObject -> (detail["message"] as? JsonPrimitive)?.contentOrNull
            ?: (detail["msg"] as? JsonPrimitive)?.contentOrNull
        else -> null
    }
}

private fun extractPlainTextError(body: String): String? {
    if (body.startsWith("<") && body.contains("</", ignoreCase = true)) {
        val title = HTML_TITLE.find(body)?.groupValues?.getOrNull(1)?.trim()
        if (!title.isNullOrBlank()) return title
        val stripped = HTML_TAGS.replace(body, " ").replace(WHITESPACE_RUN, " ").trim()
        return stripped.takeIf { it.isNotEmpty() }?.take(MAX_ERROR_DETAIL_CHARS)
    }
    val firstLine = body.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
    return firstLine.take(MAX_ERROR_DETAIL_CHARS)
}

/**
 * Scrubs any configured secret token, authorization header, API key pattern, JWT, PEM material,
 * URL query/credentials, opaque base64/hex blob, and control characters before error text can
 * leave the provider boundary.
 */
internal fun sanitizeErrorDetail(
    raw: String?,
    secrets: Collection<String> = emptyList(),
    maxChars: Int = MAX_ERROR_DETAIL_CHARS,
): String? {
    if (raw.isNullOrBlank()) return null
    var text = raw.take(4_096)
    for (secret in secrets.filter { it.length >= 3 }.sortedByDescending { it.length }) {
        text = text.replace(secret, "[REDACTED]")
    }
    text = PEM_BLOCK.replace(text, "[REDACTED]")
    text = AUTH_SCHEME.replace(text, "[REDACTED]")
    text = CREDENTIAL_ASSIGNMENT.replace(text) { match -> "${match.groupValues[1]}=[REDACTED]" }
    text = KNOWN_SECRET_TOKEN.replace(text, "[REDACTED]")
    text = URL_WITH_QUERY_OR_CRED.replace(text) { match ->
        val host = match.groupValues[1]
        val path = match.groupValues[2]
        val hasQuery = match.groupValues[3].isNotEmpty()
        if (hasQuery) "https://$host$path?[REDACTED]" else "https://$host$path"
    }
    text = LONG_OPAQUE_BLOB.replace(text, "[REDACTED]")
    text = BIDI_OR_CONTROL.replace(text, " ")
    text = WHITESPACE_RUN.replace(text, " ").trim()
    if (text.isEmpty()) return null
    val withoutRedacted = text.replace("[REDACTED]", "").replace(Regex("[\\s:;,.()\\-\\[\\]/]+"), "")
    if (withoutRedacted.isEmpty()) return null
    return if (text.length <= maxChars) text else text.take(maxChars - 1).trimEnd() + "…"
}

internal fun composeProviderErrorDetail(
    error: JsonObject?,
    status: Int?,
    secrets: Collection<String> = emptyList(),
): String? {
    val rawCode = (error?.get("code") as? JsonPrimitive)?.contentOrNull
        ?.takeIf { SAFE_CODE_IDENTIFIER.matches(it) && it.toIntOrNull() == null }
    val rawType = (error?.get("type") as? JsonPrimitive)?.contentOrNull
        ?.takeIf { SAFE_CODE_IDENTIFIER.matches(it) }
        ?: (error?.get("status") as? JsonPrimitive)?.contentOrNull
            ?.takeIf { SAFE_CODE_IDENTIFIER.matches(it) }
    val rawMessage = (error?.get("message") as? JsonPrimitive)?.contentOrNull
        ?: (error?.get("detail") as? JsonPrimitive)?.contentOrNull
    val tag = rawCode ?: rawType
    val cleanMessage = sanitizeErrorDetail(rawMessage, secrets)
    val cleanTag = tag?.takeIf { t -> secrets.none { it.isNotEmpty() && t.contains(it) } }
    val combined = when {
        cleanTag != null && cleanMessage != null && !cleanMessage.contains(cleanTag, ignoreCase = true) ->
            "$cleanTag: $cleanMessage"
        cleanMessage != null -> cleanMessage
        cleanTag != null -> cleanTag
        status != null -> "HTTP $status"
        else -> null
    }
    return sanitizeErrorDetail(combined, secrets)
}

internal data class ClassifiedTransportError(
    val code: ModelErrorCode,
    val message: String,
    val detail: String?,
)

internal fun classifyTransportException(error: Throwable, secrets: Collection<String> = emptyList()): ClassifiedTransportError = when (error) {
    is ProtocolException -> {
        val safe = error.message ?: "Protocol error"
        ClassifiedTransportError(ModelErrorCode.PROTOCOL, safe, sanitizeErrorDetail(safe, secrets))
    }
    is SocketTimeoutException, is InterruptedIOException -> ClassifiedTransportError(
        ModelErrorCode.TIMEOUT,
        "Model request failed",
        "Request timed out waiting for server response",
    )
    is UnknownHostException -> ClassifiedTransportError(
        ModelErrorCode.NETWORK,
        "Model request failed",
        "Unable to resolve server hostname (DNS)",
    )
    is SSLException -> ClassifiedTransportError(
        ModelErrorCode.NETWORK,
        "Model request failed",
        "TLS/SSL handshake or certificate error",
    )
    is ConnectException -> ClassifiedTransportError(
        ModelErrorCode.NETWORK,
        "Model request failed",
        "Connection refused by server",
    )
    is EOFException -> ClassifiedTransportError(
        ModelErrorCode.NETWORK,
        "Model request failed",
        "Server closed connection unexpectedly (EOF)",
    )
    is IllegalArgumentException, is CharacterCodingException -> ClassifiedTransportError(
        ModelErrorCode.PROTOCOL,
        "Model request failed",
        sanitizeErrorDetail(error.message, secrets) ?: error.javaClass.simpleName,
    )
    is IOException -> ClassifiedTransportError(
        ModelErrorCode.NETWORK,
        "Model request failed",
        sanitizeErrorDetail(error.message, secrets)?.let { "${error.javaClass.simpleName}: $it" }
            ?: error.javaClass.simpleName,
    )
    else -> ClassifiedTransportError(
        ModelErrorCode.UNKNOWN,
        "Model request failed",
        error.javaClass.simpleName,
    )
}
