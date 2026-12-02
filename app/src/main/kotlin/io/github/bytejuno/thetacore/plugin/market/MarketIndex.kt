package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.plugin.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Collections

internal const val MARKET_INDEX_MAX_BYTES = 2 * 1024 * 1024
internal enum class MarketPluginType { DATA, CODE, HOOK }
internal enum class MarketReviewModel { SINGLE_MAINTAINER, DUAL_REVIEW }
internal data class MarketRevocation(val revoked: Boolean, val reason: String?)
internal data class MarketVersionEntry(
    val version: String, val versionCode: Long, val apiLevel: Int, val sha256: String,
    val signerFingerprint: String?, val mirrors: List<String>, val reviewSummary: String,
    val repositoryUrl: String, val commit: String,
    val revocation: MarketRevocation,
)
internal data class MarketPluginEntry(
    val id: String, val type: MarketPluginType, val name: String, val summary: String,
    val author: String, val repositoryUrl: String, val reportUrl: String,
    val revocation: MarketRevocation, val versions: List<MarketVersionEntry>,
)
internal data class MarketIndex(
    val schema: Int, val generatedAtEpochMs: Long, val expiresAtEpochMs: Long,
    val reviewModel: MarketReviewModel, val entries: List<MarketPluginEntry>,
)

/** Parsed models alone carry no authority. Only exact-byte verification can mint this capability.
 * Keys are supplied by host configuration, never by an index or a mirror. Empty trust fails closed.
 * X.509 SubjectPublicKeyInfo Ed25519 keys work on JDK and Android API 33+ without another provider. */
internal class VerifiedMarketIndex private constructor(val index: MarketIndex, val keyFingerprint: String) {
    fun requireFresh(now: Long) {
        dataRequire(now >= index.generatedAtEpochMs && now <= index.expiresAtEpochMs, "Market index is not current",
            PluginFailureReason.CONFIRMATION_EXPIRED)
    }

    fun selection(id: String, versionCode: Long, now: Long): Pair<MarketPluginEntry, MarketVersionEntry> {
        requireFresh(now)
        val entry = index.entries.singleOrNull { it.id == id } ?: throw PluginPackageException("Unknown market plugin")
        val version = entry.versions.singleOrNull { it.versionCode == versionCode }
            ?: throw PluginPackageException("Unknown market version")
        dataRequire(!entry.revocation.revoked && !version.revocation.revoked, "Market package is revoked")
        return entry to version
    }

    companion object {
        fun verify(raw: ByteArray, signature: ByteArray, trustedKeys: List<ByteArray>, now: Long): VerifiedMarketIndex {
            dataRequire(raw.size <= MARKET_INDEX_MAX_BYTES && signature.size == 64, "Invalid signed index size")
            dataRequire(trustedKeys.isNotEmpty() && trustedKeys.size <= 16, "No bounded market trust configuration")
            val bytes = raw.copyOf()
            val signer = trustedKeys.firstOrNull { encoded ->
                try {
                    val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(encoded))
                    Signature.getInstance("Ed25519").run { initVerify(key); update(bytes); verify(signature) }
                } catch (_: java.security.GeneralSecurityException) { false }
            } ?: throw PluginPackageException("Market index signature rejected")
            return VerifiedMarketIndex(parseMarketIndex(bytes), marketDigest(signer)).also { it.requireFresh(now) }
        }
    }
}

internal fun marketDigest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }

internal fun marketUrl(raw: String): HttpUrl {
    val url = raw.toHttpUrlOrNull()
    dataRequire(raw.length <= 2048 && url != null && url.isHttps && url.username.isEmpty() &&
        url.password.isEmpty() && url.fragment == null, "Market URLs require HTTPS without credentials or fragment")
    return url!!
}

internal fun parseMarketIndex(bytes: ByteArray): MarketIndex {
    dataRequire(bytes.size <= MARKET_INDEX_MAX_BYTES, "Market index exceeds 2 MiB")
    val json = dataJson(bytes) // Strict UTF-8, duplicate keys (including escapes), depth and number syntax.
    fields(json, "schema", "generatedAtEpochMs", "expiresAtEpochMs", "reviewModel", "entries")
    dataRequire(dataInteger(json, "schema") == 1L, "Unsupported market schema")
    val generated = dataInteger(json, "generatedAtEpochMs")
    val expires = dataInteger(json, "expiresAtEpochMs")
    dataRequire(generated >= 0 && expires > generated, "Invalid market validity interval")
    val review = when (dataString(json, "reviewModel")) {
        "single_maintainer" -> MarketReviewModel.SINGLE_MAINTAINER
        "dual_review" -> MarketReviewModel.DUAL_REVIEW
        else -> throw PluginPackageException("Unknown market review model")
    }
    val entries = objects(json, "entries", 4096).map { entry ->
        fields(entry, "id", "type", "name", "summary", "author", "repositoryUrl", "reportUrl", "revoked", "revokedReason", "versions")
        val id = dataString(entry, "id").also(::checkId)
        dataRequire(id.length <= 200, "Market ID too long")
        val type = when (dataString(entry, "type")) {
            "data" -> MarketPluginType.DATA
            "code" -> MarketPluginType.CODE
            "hook" -> MarketPluginType.HOOK
            else -> throw PluginPackageException("Unknown market plugin type")
        }
        val versions = objects(entry, "versions", 256).map { version ->
            fields(version, "version", "versionCode", "apiLevel", "sha256", "signerFingerprint", "mirrors",
                "reviewSummary", "repositoryUrl", "commit", "revoked", "revokedReason")
            val code = dataInteger(version, "versionCode")
            val api = dataInteger(version, "apiLevel")
            dataRequire(code > 0 && api in 1..Int.MAX_VALUE.toLong(), "Invalid market version or API level")
            val signer = if (version["signerFingerprint"] == null || version["signerFingerprint"] == JsonNull) null
                else hash(version, "signerFingerprint")
            dataRequire(type == MarketPluginType.DATA || signer != null, "Code and hook packages need a signer")
            dataRequire(type != MarketPluginType.DATA || signer == null, "Data packages have no APK signer")
            val mirrors = version["mirrors"] as? JsonArray ?: throw PluginPackageException("mirrors must be an array")
            dataRequire(mirrors.size in 1..8, "Invalid mirror count")
            val urls = mirrors.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                ?.also(::marketUrl) ?: throw PluginPackageException("Invalid mirror URL") }
            dataRequire(urls.distinct().size == urls.size, "Duplicate mirror")
            val summary = dataString(version, "reviewSummary")
            dataRequire(summary == "reviewed_source", "Unknown review summary")
            MarketVersionEntry(dataString(version, "version"), code, api.toInt(), hash(version, "sha256"),
                signer, immutable(urls), summary, dataString(version, "repositoryUrl").also(::marketUrl),
                dataString(version, "commit").also {
                    dataRequire(Regex("(?:[0-9a-f]{40}|[0-9a-f]{64})").matches(it), "Invalid source commit")
                }, revocation(version))
        }
        dataRequire(versions.map { it.versionCode }.distinct().size == versions.size, "Duplicate market version")
        MarketPluginEntry(id, type, dataString(entry, "name"), dataString(entry, "summary"), dataString(entry, "author"),
            dataString(entry, "repositoryUrl").also(::marketUrl), dataString(entry, "reportUrl").also(::marketUrl),
            revocation(entry), immutable(versions))
    }
    dataRequire(entries.map { it.id }.distinct().size == entries.size, "Duplicate market plugin ID")
    return MarketIndex(1, generated, expires, review, immutable(entries))
}

private fun fields(json: JsonObject, vararg allowed: String) =
    dataRequire(json.keys.all { it in allowed }, "Unknown market field")
private fun objects(json: JsonObject, key: String, limit: Int): List<JsonObject> {
    val array = json[key] as? JsonArray ?: throw PluginPackageException("$key must be an array")
    dataRequire(array.size <= limit, "Too many $key")
    return array.map { it as? JsonObject ?: throw PluginPackageException("$key must contain objects") }
}
private fun hash(json: JsonObject, key: String) = dataString(json, key).also {
    dataRequire(Regex("[0-9a-f]{64}").matches(it), "Invalid $key")
}
private fun revocation(json: JsonObject): MarketRevocation {
    val value = json["revoked"] as? JsonPrimitive
    dataRequire(value != null && !value.isString && value.content in setOf("true", "false"), "revoked must be boolean")
    val reason = if ("revokedReason" in json) dataString(json, "revokedReason") else null
    val revoked = value!!.content == "true"
    dataRequire(!revoked || reason != null, "Revoked market entries require a reason")
    return MarketRevocation(revoked, reason)
}
private fun <T> immutable(values: List<T>): List<T> = Collections.unmodifiableList(values.toList())
