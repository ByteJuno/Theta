package io.github.bytejuno.thetacore.utility

import android.content.ActivityNotFoundException
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.markdown.safeMarkdownUrl
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*

internal interface UtilityBackend {
    fun readText(): String?
    fun writeText(text: String, label: String?)
    fun openUrl(url: String)
}

private const val MAX_TEXT_BYTES = 64 * 1024
private const val MAX_LABEL_BYTES = 256

private fun JsonObject.string(key: String) =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun String.validText(limit: Int) = length <= limit && '\u0000' !in this &&
    Charsets.UTF_8.newEncoder().canEncode(this) && toByteArray(Charsets.UTF_8).size <= limit

private fun schema(json: String) = Json.parseToJsonElement(json).jsonObject
private fun failure(message: String, effect: ToolEffect = ToolEffect.NONE) =
    ToolResult(message, isError = true, effect = effect)

internal fun utilityTools(backend: UtilityBackend, message: (Int) -> String): List<Tool> = listOf(
    object : Tool {
        override val id = "clipboard_read"
        override val spec = ToolSpec(id, "Read plain text from the system clipboard.",
            schema("""{"type":"object","additionalProperties":false}"""),
            risk = ToolRisk.READ, parallelSafe = true, exclusiveResource = "clipboard")

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = try {
            // The host bounds text in the model envelope and archives the full result in this session.
            val text = backend.readText()
            ToolResult(if (text.isNullOrEmpty()) message(R.string.utility_clipboard_empty) else text,
                effect = ToolEffect.NONE)
        } catch (_: SecurityException) {
            failure(message(R.string.utility_clipboard_unavailable))
        }
    },
    object : Tool {
        override val id = "clipboard_write"
        override val spec = ToolSpec(id, "Copy UTF-8 text (up to 64 KiB) with an optional label (up to 256 bytes).",
            schema("""{"type":"object","properties":{"text":{"type":"string","maxLength":65536},"label":{"type":"string","maxLength":256}},"required":["text"],"additionalProperties":false}"""),
            risk = ToolRisk.WRITE, exclusiveResource = "clipboard")

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            val text = args.string("text")
            val label = args.string("label")
            if (text == null || !text.validText(MAX_TEXT_BYTES) ||
                ("label" in args && label?.validText(MAX_LABEL_BYTES) != true)) {
                return failure(message(R.string.utility_clipboard_invalid))
            }
            return try {
                backend.writeText(text, label)
                ToolResult(message(R.string.utility_clipboard_written), effect = ToolEffect.APPLIED)
            } catch (_: SecurityException) {
                failure(message(R.string.utility_clipboard_unavailable))
            }
        }
    },
    object : Tool {
        override val id = "device_open_url"
        override val spec = ToolSpec(id, "Open an absolute HTTP or HTTPS link in an external app.",
            schema("""{"type":"object","properties":{"url":{"type":"string"}},"required":["url"],"additionalProperties":false}"""),
            risk = ToolRisk.DEVICE_CONTROL, exclusiveResource = "screen")

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            val url = args.string("url")?.let(::safeMarkdownUrl)
                ?: return failure(message(R.string.utility_url_invalid))
            return try {
                backend.openUrl(url)
                ToolResult(message(R.string.utility_url_opened), effect = ToolEffect.APPLIED)
            } catch (_: ActivityNotFoundException) {
                failure(message(R.string.utility_url_missing))
            } catch (_: SecurityException) {
                failure(message(R.string.utility_url_denied))
            }
        }
    },
)
