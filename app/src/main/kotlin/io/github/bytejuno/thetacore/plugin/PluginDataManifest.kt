package io.github.bytejuno.thetacore.plugin

import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class LocalizedPluginText(
    val name: String? = null,
    val summary: String? = null,
)

private val LOCALE_TAG_REGEX = Regex("^[a-z]{2,3}(?:-[a-z0-9]{2,8})*$")
private const val LOCALES_MAX_COUNT = 16
private const val LOCALE_NAME_MAX_CHARS = 200
private const val LOCALE_SUMMARY_MAX_CHARS = 2048
private val LOCALE_ENTRY_KEYS = setOf("name", "summary")

internal fun normalizeLocaleTag(raw: String): String =
    raw.trim().replace('_', '-').lowercase(java.util.Locale.ROOT)

private fun validLocaleText(element: JsonElement?, maxChars: Int, key: String, strict: Boolean): String? {
    if (element == null) return null
    val primitive = element as? JsonPrimitive
    val value = primitive?.takeIf { it.isString }?.content
    val ok = value != null && value.isNotBlank() && value.length <= maxChars && value.none { it < ' ' }
    if (!ok) {
        if (strict) throw PluginPackageException("Invalid locale $key")
        return null
    }
    return value
}

/** Parse optional BCP-47 localization table (`{ "zh": { "name": "...", "summary": "..." } }`).
 * Strict mode rejects malformed entries (data manifests); non-strict skips them (companion stats / legacy). */
internal fun parsePluginLocales(element: JsonElement?, strict: Boolean = false): Map<String, LocalizedPluginText> {
    if (element == null) return emptyMap()
    if (element == JsonNull) {
        if (strict) throw PluginPackageException("locales must be an object")
        return emptyMap()
    }
    val obj = element as? JsonObject ?: run {
        if (strict) throw PluginPackageException("locales must be an object")
        return emptyMap()
    }
    if (strict && (obj.isEmpty() || obj.size > LOCALES_MAX_COUNT)) {
        throw PluginPackageException("locales must contain 1..$LOCALES_MAX_COUNT entries")
    }
    val out = linkedMapOf<String, LocalizedPluginText>()
    for ((rawTag, rawEntry) in obj) {
        if (out.size >= LOCALES_MAX_COUNT) {
            if (strict) throw PluginPackageException("Too many locale entries")
            break
        }
        val tag = normalizeLocaleTag(rawTag)
        if (!LOCALE_TAG_REGEX.matches(tag)) {
            if (strict) throw PluginPackageException("Invalid locale tag: $rawTag")
            continue
        }
        if (tag in out) {
            if (strict) throw PluginPackageException("Duplicate locale tag: $tag")
            continue
        }
        val entry = rawEntry as? JsonObject ?: run {
            if (strict) throw PluginPackageException("Locale entry '$tag' must be an object")
            continue
        }
        if (strict && entry.keys.any { it !in LOCALE_ENTRY_KEYS }) {
            throw PluginPackageException("Unsupported field in locale '$tag'")
        }
        val name = validLocaleText(entry["name"], LOCALE_NAME_MAX_CHARS, "$tag.name", strict)
        val summary = validLocaleText(entry["summary"], LOCALE_SUMMARY_MAX_CHARS, "$tag.summary", strict)
        if (name == null && summary == null) {
            if (strict) throw PluginPackageException("Locale '$tag' must define name or summary")
            continue
        }
        out[tag] = LocalizedPluginText(name = name, summary = summary)
    }
    return out
}

internal fun localeLookupOrder(locale: java.util.Locale): List<String> {
    val result = mutableListOf<String>()
    fun add(tag: String) {
        val norm = normalizeLocaleTag(tag)
        if (norm.isNotEmpty() && norm !in result) result += norm
    }
    val languageTag = locale.toLanguageTag()
    if (languageTag.isNotBlank() && languageTag != "und") add(languageTag)
    val lang = locale.language.orEmpty().lowercase(java.util.Locale.ROOT)
    val script = locale.script.orEmpty().lowercase(java.util.Locale.ROOT)
    val country = locale.country.orEmpty().lowercase(java.util.Locale.ROOT)
    if (lang.isNotEmpty() && script.isNotEmpty()) add("$lang-$script")
    if (lang.isNotEmpty() && country.isNotEmpty()) add("$lang-$country")
    if (lang.isNotEmpty()) add(lang)
    return result
}

internal fun resolveLocalizedPluginText(
    locales: Map<String, LocalizedPluginText>,
    locale: java.util.Locale,
): LocalizedPluginText? {
    if (locales.isEmpty()) return null
    var name: String? = null
    var summary: String? = null
    for (tag in localeLookupOrder(locale)) {
        val entry = locales[tag] ?: continue
        if (name == null && !entry.name.isNullOrBlank()) name = entry.name
        if (summary == null && !entry.summary.isNullOrBlank()) summary = entry.summary
        if (name != null && summary != null) break
    }
    return if (name != null || summary != null) LocalizedPluginText(name = name, summary = summary) else null
}

/** Data metadata deliberately has no ThetaPlugin entry point or signer identity. */
internal data class PluginDataManifest(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Long,
    val apiLevel: Int,
    val provides: List<String>,
    val declares: List<String>,
    val summary: String? = null,
    val locales: Map<String, LocalizedPluginText> = emptyMap(),
)

/** Display-only destination, never an instruction to connect or supply credentials. */
internal data class PluginDataDestination(val path: String, val url: String, val host: String)

internal fun readPluginDataManifest(bytes: ByteArray, hostApiLevel: Int): PluginDataManifest {
    dataRequire(bytes.size <= 64 * 1024, "Data manifest is too large")
    val json = dataJson(bytes)
    val allowed = setOf("schema", "type", "id", "name", "version", "versionCode", "apiLevel",
        "provides", "declares", "requires", "hooks", "summary", "locales")
    dataRequire(json.keys.all { it in allowed }, "Unsupported data manifest field")
    dataRequire(dataInteger(json, "schema") == 1L, "Unsupported data schema; expected 1")
    dataRequire(dataString(json, "type") == "data", "Expected an explicit data ZIP")
    val id = dataString(json, "id")
    checkId(id)
    dataRequire(id.length <= 200, "Data plugin id is too long")
    val versionCode = dataInteger(json, "versionCode")
    val api = dataInteger(json, "apiLevel")
    dataRequire(versionCode >= 1, "Invalid data versionCode")
    dataRequire(api in 1L..hostApiLevel.toLong(), "Unsupported data API level")
    if ("requires" in json) {
        val requires = parsePluginRequirements(json)
        dataRequire(!requires.requiresAny, "Data ZIP cannot require native execution")
    }
    if ("hooks" in json) {
        val hooks = json["hooks"] as? JsonArray
            ?: throw PluginPackageException("hooks must be an array")
        dataRequire(hooks.isEmpty(), "Hook data is not supported by this slice")
    }
    val summary = if ("summary" in json) dataString(json, "summary") else null
    val locales = parsePluginLocales(json["locales"], strict = true)
    return PluginDataManifest(id, dataString(json, "name"), dataString(json, "version"),
        versionCode, api.toInt(), dataStrings(json, "provides"), dataStrings(json, "declares"),
        summary = summary, locales = locales)
}

internal fun dataUtf8(bytes: ByteArray): String = try {
    val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    dataRequire(text.none { it < ' ' && it != '\n' && it != '\r' && it != '\t' }, "Binary data is not supported")
    text
} catch (error: java.nio.charset.CharacterCodingException) {
    throw PluginPackageException("Invalid UTF-8 data")
}

internal fun dataJson(bytes: ByteArray): JsonObject {
    val text = dataUtf8(bytes)
    try {
        // Nonrecursive lexical/structural gate runs BEFORE the tree parser. In
        // particular, Json's default mode still accepts some bare primitives.
        checkDataJsonSyntax(text)
        val result = Json.parseToJsonElement(text)
        checkDataJsonPrimitives(result)
        return result as? JsonObject ?: throw PluginPackageException("Data JSON must be an object")
    } catch (error: kotlinx.serialization.SerializationException) {
        throw PluginPackageException("Invalid data JSON: ${error.message}")
    }
}

private val dataJsonNumber = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
private val dataJsonInteger = Regex("-?(0|[1-9][0-9]*)")

/** Keep exact number lexemes, with no Double rounding/overflow or string coercion. */
private fun checkDataJsonPrimitives(value: JsonElement) {
    when (value) {
        is JsonObject -> value.values.forEach(::checkDataJsonPrimitives)
        is JsonArray -> value.forEach(::checkDataJsonPrimitives)
        is JsonPrimitive -> dataRequire(value.isString || value.content in setOf("true", "false", "null") ||
            dataJsonNumber.matches(value.content), "Invalid JSON primitive")
    }
}

/** States are next-token expectations; only the initial states allow an empty container. */
private enum class DataJsonNext { FIRST_KEY, KEY, COLON, FIRST_VALUE, VALUE, COMMA }
private class DataJsonScope(val objectScope: Boolean) {
    val keys = mutableSetOf<String>()
    var next = if (objectScope) DataJsonNext.FIRST_KEY else DataJsonNext.FIRST_VALUE
}

/**
 * Bounded iterative syntax gate, not a second value parser. Only string keys
 * are decoded (by the SAME Json implementation) to detect escaped duplicates.
 * All schema reads subsequently use the single validated JsonElement tree.
 */
private fun checkDataJsonSyntax(text: String) {
    val scopes = mutableListOf<DataJsonScope>()
    var rootSeen = false
    var index = 0
    while (index < text.length) {
        val char = text[index]
        if (char in " \t\r\n") { index++; continue }
        val scope = scopes.lastOrNull()
        if (char == '}' || char == ']') {
            dataRequire(scope != null && scope.objectScope == (char == '}'), "Unbalanced data JSON")
            dataRequire(scope!!.next == DataJsonNext.COMMA ||
                scope.next == DataJsonNext.FIRST_KEY || scope.next == DataJsonNext.FIRST_VALUE,
                "Incomplete JSON container or trailing comma")
            scopes.removeAt(scopes.lastIndex)
            index++
            continue
        }
        if (scope?.next == DataJsonNext.COLON) {
            dataRequire(char == ':', "Expected JSON colon")
            scope.next = DataJsonNext.VALUE
            index++
            continue
        }
        if (scope?.next == DataJsonNext.COMMA) {
            dataRequire(char == ',', "Expected JSON comma")
            scope.next = if (scope.objectScope) DataJsonNext.KEY else DataJsonNext.VALUE
            index++
            continue
        }
        val key = scope?.next == DataJsonNext.FIRST_KEY || scope?.next == DataJsonNext.KEY
        dataRequire(!key || char == '"', "JSON keys must be quoted")
        if (scope == null) {
            dataRequire(!rootSeen, "Trailing JSON content")
            rootSeen = true
        }
        if (char == '"') {
            val start = index++
            while (index < text.length && text[index] != '"') {
                dataRequire(text[index] >= ' ', "Unescaped JSON control character")
                if (text[index++] == '\\') {
                    dataRequire(index < text.length, "Unterminated JSON escape")
                    val escape = text[index++]
                    if (escape == 'u') {
                        dataRequire(index + 4 <= text.length && (index until index + 4).all {
                            text[it] in '0'..'9' || text[it] in 'a'..'f' || text[it] in 'A'..'F'
                        }, "Invalid JSON Unicode escape")
                        index += 4
                    } else dataRequire(escape in "\"\\/bfnrt", "Invalid JSON escape")
                }
            }
            dataRequire(index < text.length, "Unterminated JSON string")
            index++
            if (key) {
                val decoded = (Json.parseToJsonElement(text.substring(start, index)) as JsonPrimitive).content
                dataRequire(scope!!.keys.add(decoded), "Duplicate JSON key")
                scope.next = DataJsonNext.COLON
                continue
            }
        } else if (char == '{' || char == '[') {
            dataRequire(scopes.size < 32, "Data JSON nesting exceeds limit")
            scope?.next = DataJsonNext.COMMA
            scopes.add(DataJsonScope(char == '{'))
            index++
            continue
        } else {
            val start = index
            while (index < text.length && text[index] !in " \t\r\n,]}:{[\"") index++
            dataRequire(index > start, "Expected JSON value")
            val token = text.substring(start, index)
            dataRequire(token in setOf("true", "false", "null") || dataJsonNumber.matches(token), "Invalid JSON primitive")
        }
        scope?.next = DataJsonNext.COMMA
    }
    dataRequire(rootSeen && scopes.isEmpty(), "Incomplete data JSON")
}

private fun dataQuotedString(value: JsonElement?, key: String): String =
    (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw PluginPackageException("$key must be a string")

internal fun dataString(json: JsonObject, key: String): String {
    val value = dataQuotedString(json[key], key)
    dataRequire(value.isNotBlank() && value.length <= 2048 && value.none { it < ' ' }, "Invalid $key")
    return value
}

internal fun dataInteger(json: JsonObject, key: String): Long {
    val value = json[key] as? JsonPrimitive
    dataRequire(value != null && !value.isString && dataJsonInteger.matches(value.content), "$key must be an integer")
    return value!!.content.toLongOrNull() ?: throw PluginPackageException("$key exceeds integer range")
}

internal fun dataStrings(json: JsonObject, key: String): List<String> {
    if (key !in json) return emptyList()
    val values = json[key] as? JsonArray ?: throw PluginPackageException("$key must be an array")
    dataRequire(values.size <= 64, "Too many $key")
    return values.map { element ->
        val value = dataQuotedString(element, key)
        dataRequire(value.isNotBlank() && value.length <= 128 && value.none { it < ' ' || it.isISOControl() }, "Invalid $key")
        value
    }.also { dataRequire(it.distinct().size == it.size, "Duplicate $key") }
}

internal fun readDataDestination(path: String, bytes: ByteArray): PluginDataDestination? {
    // Themes have no network destination. Parse them only in readThemes, where malformed
    // JSON/UTF-8 isolates the entry rather than rejecting otherwise usable package content.
    if (path.startsWith("themes/") || path.startsWith("locales/")) return null
    if (path.startsWith("skills/")) {
        dataUtf8(bytes) // Markdown only, no shell/script execution or SKILL frontmatter semantics.
        return null
    }
    val json = dataJson(bytes)
    val key = when {
        path.startsWith("providers/") -> {
            dataString(json, "id")
            dataString(json, "name")
            dataRequire(dataString(json, "protocol") in setOf("openai-chat", "openai-responses", "anthropic", "gemini"),
                "Unsupported provider protocol")
            if ("models" in json) {
                val models = json["models"] as? JsonArray ?: throw PluginPackageException("models must be an array")
                dataRequire(models.all { it is JsonObject }, "models must contain objects")
            }
            if ("compat" in json) dataRequire(json["compat"] is JsonObject, "compat must be an object")
            "baseUrl"
        }
        path.startsWith("mcp/") -> {
            dataString(json, "id")
            dataString(json, "name")
            dataString(json, "auth") // Values beyond the documented example are not assigned semantics.
            "url"
        }
        else -> return null // Persona and language object schemas are not yet specified.
    }
    val value = dataString(json, key)
    val uri = try { URI(value) } catch (error: java.net.URISyntaxException) {
        throw PluginPackageException("Invalid $key")
    }
    dataRequire(uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank() &&
        uri.rawUserInfo == null && uri.rawFragment == null && uri.port in -1..65535, "Invalid $key destination")
    return PluginDataDestination(path, value, uri.host.lowercase(java.util.Locale.ROOT))
}

internal fun dataRequire(condition: Boolean, message: String, reason: PluginFailureReason = PluginFailureReason.UNKNOWN) {
    if (!condition) throw PluginPackageException(message, reason)
}
