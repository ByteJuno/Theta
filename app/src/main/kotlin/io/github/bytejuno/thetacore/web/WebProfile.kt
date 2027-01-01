package io.github.bytejuno.thetacore.web

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

internal enum class WebService { DEEPSEEK, CUSTOM }
internal enum class ReaderFormat(vararg val types: String) {
    JSON("application/json"),
    TEXT("text/markdown", "text/plain"),
    HTML("text/html", "application/xhtml+xml");

    val accept = types.joinToString()
}
internal const val DEEPSEEK_WEB = "https://api.deepseek.com"
internal const val SEARCH_BODY = """{"query":{{query_json}},"count":{{count}}}"""
internal const val FETCH_BODY = """{"url":{{url_json}}}"""
private const val BEARER = "Authorization: Bearer {{api_key}}"
private val slots = Regex("""\{\{([^{}]+)}}""")
private val fieldPath = Regex("""[\w-]+(?:\.[\w-]+){0,15}""")

/** Only the fixed endpoint determines the origin. A tool argument can supply a JSON value
 * or a query parameter, never a host, a path segment, an HTTP header or the API key. */
internal data class WebProfile(
    val service: WebService,
    val endpoint: String = if (service == WebService.DEEPSEEK) DEEPSEEK_WEB else "",
    val key: String = "",
    val post: Boolean = true,
    val headers: String = "",
    val body: String = "",
    val resultsPath: String = "results",
    val titlePath: String = "title",
    val urlPath: String = "url",
    val textPath: String = "",
    val readerFormat: ReaderFormat = ReaderFormat.JSON,
) {
    override fun toString() = "WebProfile(redacted)"

    fun encode() = buildJsonObject {
        put("service", service.name)
        put("endpoint", endpoint)
        put("key", key)
        put("post", post)
        put("headers", headers)
        put("body", body)
        put("results", resultsPath)
        put("title", titlePath)
        put("url", urlPath)
        put("text", textPath)
        if (readerFormat != ReaderFormat.JSON) put("readerFormat", readerFormat.name)
    }

    companion object {
        fun decode(obj: JsonObject): WebProfile {
            fun value(name: String) = obj.getValue(name).jsonPrimitive.also { require(it.isString) }.content
            return WebProfile(WebService.valueOf(value("service")), value("endpoint"), value("key"),
                obj.getValue("post").jsonPrimitive.boolean, value("headers"), value("body"),
                value("results"), value("title"), value("url"), value("text"),
                if ("readerFormat" in obj) ReaderFormat.valueOf(value("readerFormat")) else ReaderFormat.JSON)
        }
    }

    fun validate(fetch: Boolean) {
        require(endpoint.length <= 4096 && headers.length <= 2048 && body.length <= 4096)
        require(key.length <= 4096 && key.all { it.code in 33..126 })
        require(listOf(titlePath, urlPath, resultsPath, textPath).all { it.length <= 256 })
        if (readerFormat == ReaderFormat.JSON) require(listOf(titlePath, urlPath, resultsPath, textPath.ifBlank { "content" }).all {
            it == "$" || fieldPath.matches(it)
        })
        if (service == WebService.DEEPSEEK) {
            require(key.isNotBlank() && this == WebProfile(service, endpoint, key))
        }
        request(sample(fetch), if (fetch) null else 5)
    }

    private fun sample(fetch: Boolean) = if (fetch) "https://example.org/" else "Theta"

    // The preview deliberately omits header values, query values and all user-supplied literals.
    fun preview(fetch: Boolean): String {
        val req = copy(key = if (key.isEmpty()) "" else "preview").request(sample(fetch), if (fetch) null else 5)
        val url = req.url
        return buildString {
            append(req.method).append(" ").append(url.newBuilder().encodedPath("/").query(null).build())
            if (url.querySize > 0) append(url.queryParameterNames.joinToString("&", "?") { "$it=…" })
            req.headers.names().forEach { append("\n").append(it).append(": …") }
            req.body?.let { payload ->
                val json = Json.parseToJsonElement(Buffer().also { payload.writeTo(it) }.readUtf8())
                append("\n").append(json.maskLiterals())
            }
        }
    }

    private fun JsonElement.maskLiterals(): JsonElement = when (this) {
        is JsonObject -> JsonObject(mapValues { it.value.maskLiterals() })
        is JsonArray -> JsonArray(map { it.maskLiterals() })
        else -> JsonPrimitive("…")
    }

    fun request(input: String, count: Int?): Request {
        val fetch = count == null
        val deep = service == WebService.DEEPSEEK
        val term = if (deep && !fetch) input.trim().let { it.take(it.offsetByCodePoints(0, minOf(128, it.codePointCount(0, it.length)))) } else input
        val operation = if (fetch) "fetch" else "search"
        val target = if (deep) deepEndpoint(operation) else customEndpoint(term, count)
        require(readerFormat == ReaderFormat.JSON || (fetch && !deep))
        val builder = Request.Builder().url(target).header("Accept", readerFormat.accept)
        val lines = if (deep || headers.isBlank() && key.isNotEmpty()) BEARER else headers
        var usedKey = false
        val seen = mutableSetOf<String>()
        for (line in lines.lineSequence().filter { it.isNotBlank() }) {
            val name = line.substringBefore(':').trim()
            val value = line.substringAfter(':', "").trim()
            val lower = name.lowercase()
            require(name.matches(Regex("[A-Za-z0-9-]+")) && value.isNotBlank() && seen.add(lower))
            require(lower !in setOf("host", "content-length", "transfer-encoding", "connection", "te",
                "upgrade", "trailer", "cookie", "expect", "accept-encoding", "content-type", "forwarded") &&
                !lower.startsWith("proxy-") && !lower.startsWith("x-forwarded-"))
            val expanded = slots.replace(value) {
                require(it.groupValues[1] == "api_key" && key.isNotEmpty())
                usedKey = true
                key
            }
            builder.header(name, expanded)
        }
        require(usedKey || key.isEmpty())
        if (post) {
            val template = when {
                deep && !fetch -> """{"query":{{query_json}},"count":{{count}},"need_content":false}"""
                body.isNotBlank() -> body
                fetch -> FETCH_BODY
                else -> SEARCH_BODY
            }
            val rendered = renderWebBody(template, term, count)
            builder.post(rendered.toRequestBody("application/json; charset=utf-8".toMediaType()))
        }
        return builder.build()
    }

    private fun deepEndpoint(operation: String): HttpUrl {
        require('?' !in endpoint && '#' !in endpoint)
        val base = endpoint.trimEnd('/')
        val url = when {
            base.endsWith("/tools/$operation") -> base
            base.endsWith("/tools") -> "$base/$operation"
            base.endsWith("/v1") -> "$base/tools/$operation"
            else -> "$base/v1/tools/$operation"
        }
        return checkedEndpoint(url)
    }

    private fun customEndpoint(input: String, count: Int?): HttpUrl {
        require('#' !in endpoint && '{' !in endpoint.substringBefore('?') && '}' !in endpoint.substringBefore('?'))
        val base = checkedEndpoint(endpoint)
        val builder = base.newBuilder().query(null)
        val argument = if (count == null) "url" else "query"
        var usedInput = false
        var usedCount = false
        for (i in 0 until base.querySize) {
            val name = base.queryParameterName(i)
            require('{' !in name && '}' !in name)
            val value = base.queryParameterValue(i)?.let { value ->
                slots.replace(value) {
                    require(!post)
                    when (it.groupValues[1]) {
                        argument -> { usedInput = true; input }
                        "count" -> { usedCount = true; requireNotNull(count).toString() }
                        else -> error("Unsupported placeholder")
                    }
                }
            }
            builder.addQueryParameter(name, value)
        }
        if (!post && !usedInput) builder.setQueryParameter(if (count == null) "url" else "q", input)
        if (!post && count != null && !usedCount) builder.setQueryParameter("count", count.toString())
        return builder.build()
    }
}

// Match whole JSON strings before looking for unquoted slots. Inserted data is never scanned again.
private val bodyToken = Regex(""""(?:[^"\\]++|\\.)*+"|""" + slots.pattern)

private fun renderWebBody(template: String, term: String, count: Int?): String {
    val argument = if (count == null) "url" else "query"
    var used = false
    val rendered = bodyToken.replace(template) { match ->
        val token = match.value
        if ("{{" !in token) return@replace token
        // A slot belongs to a value, never to a key or part of a number.
        var before = match.range.first - 1
        var after = match.range.last + 1
        while (before >= 0 && template[before].isWhitespace()) before--
        while (after < template.length && template[after].isWhitespace()) after++
        require(before >= 0 && template[before] in ":[,")
        require(after < template.length && template[after] in ",]}")
        if (token.startsWith('"')) {
            val literal = Json.parseToJsonElement(token).jsonPrimitive.content
            val value = slots.replace(literal) { slot ->
                when (slot.groupValues[1]) {
                    argument -> { used = true; term }
                    "count" -> requireNotNull(count).toString()
                    else -> error("Unsupported string placeholder")
                }
            }
            JsonPrimitive(value).toString()
        } else {
            when (match.groupValues[1]) {
                "${argument}_json" -> { used = true; JsonPrimitive(term).toString() }
                "count" -> requireNotNull(count).toString()
                else -> error("Unsupported value placeholder")
            }
        }
    }
    require(used && Json.parseToJsonElement(rendered) is JsonObject)
    return rendered
}

private fun checkedEndpoint(raw: String): HttpUrl = webUrl(raw).also {
    if (!publicServiceHost(it)) throw WebFailure(WebError.ADDRESS)
}

internal fun publicServiceHost(url: HttpUrl): Boolean {
    val host = url.host.trimEnd('.')
    if (host != url.host || ('.' !in host && ':' !in host) || host.endsWith(".localhost") ||
        host.endsWith(".local")) return false
    if (host.all { it.isDigit() || it == '.' } && host.count { it == '.' } != 3) return false
    return checkLiteralHostAllowed(url)
}

internal fun JsonElement.webPath(path: String): JsonElement? {
    if (path == "$") return this
    var value: JsonElement = this
    for (part in path.split('.')) {
        value = when (val current = value) {
            is JsonObject -> current[part]
            is JsonArray -> part.toIntOrNull()?.let { current.getOrNull(it) }
            else -> null
        } ?: return null
    }
    return value
}

internal fun JsonElement.webText(path: String) =
    (webPath(path) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

internal suspend fun fetchPage(http: WebHttp, url: String, profile: WebProfile?): JsonObject {
    if (profile == null) return extractWebPage(http.get(url))
    val page = webUrl(url)
    http.validateRemoteTarget(page)
    val response = http.request(profile.request(page.toString(), null))
    return readerResult(page, profile, response)
}

private fun readerResult(page: HttpUrl, profile: WebProfile, response: WebResponse): JsonObject {
    val bytes = response.bytes
    if (profile.readerFormat != ReaderFormat.JSON) {
        require(profile.service == WebService.CUSTOM)
        val media = response.type.toMediaTypeOrNull() ?: throw WebFailure(WebError.RESPONSE)
        if ("${media.type}/${media.subtype}" !in profile.readerFormat.types) throw WebFailure(WebError.RESPONSE)
        val document = if (profile.readerFormat == ReaderFormat.HTML) {
            // Resolve relative links against the requested document, never the reader's API endpoint.
            extractWebPage(WebResponse(page, response.type, bytes))
        } else {
            val decoded = try {
                (media.charset() ?: Charsets.UTF_8).newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) { throw WebFailure(WebError.RESPONSE) }
            if (decoded.any { it.isISOControl() && it !in "\n\t\r" }) throw WebFailure(WebError.RESPONSE)
            buildJsonObject {
                put("url", page.toString())
                put("title", "")
                put("text", decoded.removePrefix("\uFEFF"))
                put("links", JsonArray(emptyList()))
            }
        }
        if (document.webText("text").isBlank()) throw WebFailure(WebError.RESPONSE)
        return JsonObject(document + ("source" to JsonPrimitive("custom")))
    }
    val json = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true))
    val text = json.webText(profile.textPath.ifBlank { "content" }).trim()
    if (text.isEmpty() || (json as? JsonObject)?.get("error")?.let { it != JsonNull } == true) {
        throw WebFailure(WebError.RESPONSE)
    }
    return buildJsonObject {
        put("source", profile.service.name.lowercase())
        put("url", page.toString())
        put("title", json.webText(profile.titlePath).take(512))
        put("text", text)
        put("links", JsonArray(emptyList()))
    }
}

/** Parse pasted sample data through the same mapping as the tools, without sending a request. */
internal fun WebProfile.previewResult(sample: String, fetch: Boolean): String {
    require(sample.length in 1..16_384)
    val url = webUrl("https://example.org/")
    val bytes = sample.toByteArray()
    if (fetch) {
        val sampleType = readerFormat.types.first()
        val page = readerResult(url, this, WebResponse(url, sampleType, bytes))
        return listOf(page.webText("title"), page.webText("text").take(512)).filter { it.isNotBlank() }.joinToString("\n")
    }
    val response = WebResponse(url, "application/json", bytes)
    val result = searchResults(SearchBackend.valueOf(service.name), response, 1, this)
    val item = result.getValue("results").jsonArray.first()
    return listOf("title", "url", "snippet").map { item.webText(it).take(512) }
        .filter { it.isNotBlank() }.joinToString("\n")
}
