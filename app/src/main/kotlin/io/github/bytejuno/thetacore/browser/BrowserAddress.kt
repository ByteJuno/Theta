package io.github.bytejuno.thetacore.browser

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val BLANK_PAGE = "about:blank"
private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
private val authorityPort = Regex("^(?:localhost|[^/:?#\\s]+\\.[^/:?#\\s]+):[0-9]+(?:[/#?].*)?$", RegexOption.IGNORE_CASE)
private fun String.validInput() = isNotEmpty() && length <= 8192 && none {
    it.isISOControl() || it == '\\' || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'
}

/** Only the foreground address editor interprets keywords. A reply link must already be an absolute URL. */
internal fun browserLink(raw: String): String? {
    if (!raw.validInput() || !raw.startsWith("https://", true) && !raw.startsWith("http://", true)) return null
    val authority = raw.substringAfter("://").takeWhile { it !in "/#?" }
    if (authority.isBlank() || '@' in authority || authority.any(Char::isWhitespace)) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return url.toString().takeIf { it.length <= 8192 }
}

internal fun browserAddress(raw: String): String? {
    val value = raw.trim()
    if (!value.validInput()) return null
    if (scheme.containsMatchIn(value) && !authorityPort.matches(value)) return browserLink(value)
    val host = value.takeWhile { it !in "/?#" }
    if ('@' in host && host.none(Char::isWhitespace)) return null
    if (host.none(Char::isWhitespace) && ('.' in host || host.substringBefore(':').equals("localhost", true) ||
        host.startsWith('['))) return browserLink("https://" + value)
    if (value.startsWith('/') || value.contains("://")) return null
    return "https://duckduckgo.com/".toHttpUrl().newBuilder().addQueryParameter("q", value).build().toString()
        .takeIf { it.length <= 8192 }
}

internal fun browserSite(raw: String): String = browserLink(raw)?.toHttpUrl()?.let {
    val host = if (':' in it.host) "[" + it.host + "]" else it.host
    val port = if ((it.isHttps && it.port == 443) || (!it.isHttps && it.port == 80)) "" else ":" + it.port
    host + port
}.orEmpty()
