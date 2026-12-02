package io.github.bytejuno.thetacore.web

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import org.jsoup.Jsoup
import java.net.InetAddress

internal fun duckDuckGoResults(response: WebResponse, count: Int): JsonObject {
    if (response.status == 202) throw WebFailure(WebError.RATE_LIMITED)
    if (response.status != 200) throw WebFailure(WebError.RESPONSE)
    val media = response.type.toMediaTypeOrNull() ?: throw WebFailure(WebError.RESPONSE)
    if ("${media.type}/${media.subtype}" !in setOf("text/html", "application/xhtml+xml")) throw WebFailure(WebError.RESPONSE)
    val page = Jsoup.parse(response.bytes.inputStream(), media.charset()?.name(), response.url.toString())
    if (page.selectFirst("#challenge-form, .anomaly-modal, input[name=captcha], iframe[src*=captcha]") != null) {
        throw WebFailure(WebError.RATE_LIMITED)
    }
    val rows = page.select("div.result").asSequence().mapNotNull { row ->
        if (row.hasClass("result--ad") || row.selectFirst(".badge--ad") != null) return@mapNotNull null
        val link = row.selectFirst("a.result__a[href]") ?: return@mapNotNull null
        val url = resultUrl(response.url, link.attr("href")) ?: return@mapNotNull null
        buildJsonObject {
            put("title", link.text().take(512))
            put("url", url.toString())
            put("snippet", row.selectFirst(".result__snippet")?.text().orEmpty().take(2000))
            put("publishedAt", JsonNull)
        }
    }.distinctBy { it["url"] }.take(count).toList()
    if (rows.isEmpty() && page.selectFirst("#links, .results, .no-results") == null) throw WebFailure(WebError.RESPONSE)
    return buildJsonObject { put("source", "duckduckgo"); put("results", JsonArray(rows)) }
}

private val duckDuckGoHosts = setOf("duckduckgo.com", "html.duckduckgo.com")
private val numericHost = Regex("""(?:0x[0-9a-f]+|[0-9]+)(?:\.(?:0x[0-9a-f]+|[0-9]+))*""")

private fun resultUrl(base: HttpUrl, href: String): HttpUrl? {
    if (href.isBlank() || href.startsWith('#')) return null
    val link = base.resolve(href) ?: return null
    if (link.scheme != "https" || link.username.isNotEmpty() || link.password.isNotEmpty()) return null
    val wrapper = link.host.trimEnd('.') in duckDuckGoHosts
    val raw = when {
        wrapper && link.encodedPath == "/y.js" -> return null
        wrapper && link.encodedPath == "/l/" -> link.queryParameter("uddg") ?: return null
        else -> link.toString()
    }
    val url = try { webUrl(raw) } catch (_: WebFailure) { return null }
    if (url.toString().length > 2048) return null
    val host = url.host.trimEnd('.')
    if (host in duckDuckGoHosts && url.encodedPath in setOf("/y.js", "/l/")) return null
    // Check literal addresses without resolving result domains. WebHttp validates and pins DNS at fetch time.
    if (':' in host) {
        // HttpUrl has already parsed and canonicalized this IPv6 literal.
        if (!publicWebAddress(InetAddress.getByName(host))) return null
    } else if (numericHost.matches(host)) {
        val octets = host.split('.')
        if (octets.size != 4) return null
        val bytes = octets.map { part ->
            val n = part.toIntOrNull()?.takeIf { it in 0..255 && it.toString() == part } ?: return null
            n.toByte()
        }.toByteArray()
        if (!publicWebAddress(InetAddress.getByAddress(bytes))) return null
    } else if ('.' !in host || host.endsWith(".localhost") || host.endsWith(".local")) return null
    return url
}
