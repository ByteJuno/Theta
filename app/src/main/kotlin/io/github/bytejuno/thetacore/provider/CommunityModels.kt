package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.provider.openai.DiscoveredModel
import io.github.bytejuno.thetacore.usage.ModelPrice
import io.github.bytejuno.thetacore.usage.UsagePricingCatalog
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Metadata for reviewing this provider's offer, never a global price or a request override. */
internal data class CatalogDetails(val price: ModelPrice?, val reasoning: Boolean?, val release: String?)

internal data class CommunityProvider(
    val id: String, val name: String, val endpoint: String, val protocol: String,
    val models: Map<String, DiscoveredModel>, val preset: BuiltinProviderPreset?,
    val details: Map<String, CatalogDetails> = emptyMap(),
) {
    fun matches(query: String) = name.contains(query, true) || id.contains(query, true) ||
        endpoint.contains(query, true) || models.values.any {
            it.id.contains(query, true) || it.displayName?.contains(query, true) == true
        }

    fun addTo(existing: List<EnabledModel>, selected: List<String>, levels: List<String>?): List<EnabledModel> {
        val known = existing.mapTo(hashSetOf()) { it.modelId }
        val imported = selected.distinct().filterNot { it in known }.map { id ->
            val entry = models.getValue(id)
            buildImportedModel(id, entry, overrideReasoningLevels = levels)
        }
        require(existing.size + imported.size <= PROVIDER_MODEL_LIMIT)
        return existing + imported
    }
}

private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.intOrNull

private fun JsonObject.catalogDetails(): CatalogDetails {
    val cost = get("cost") as? JsonObject
    fun rate(key: String) = (cost?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }
        ?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 }
    val input = rate("input")
    val output = rate("output")
    val price = if (input != null && output != null) ModelPrice(input, output) else null
    val reasoning = (get("reasoning") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    val release = str("release_date")?.let {
        try {
            when (it.length) {
                7 -> YearMonth.parse(it).toString()
                10 -> LocalDate.parse(it).toString()
                else -> null
            }
        } catch (_: DateTimeParseException) { null }
    }
    return CatalogDetails(price, reasoning, release)
}

internal fun communityProviders(raw: String): List<CommunityProvider> {
    val presets = BuiltinProviderPresets.all.associateBy { it.id }
    return Json.parseToJsonElement(raw).jsonObject.entries.mapNotNull provider@{ (id, value) ->
        val p = value as? JsonObject ?: return@provider null
        val preset = presets[when (id) {
            "google" -> "gemini"
            "alibaba-cn" -> "bailian"
            "moonshotai-cn" -> "moonshot"
            else -> id
        }]?.takeUnless { it.category == BuiltinProviderCategory.LOCAL }
        val protocol = when (p.str("npm")) {
            "@ai-sdk/anthropic" -> "anthropic"
            "@ai-sdk/google" -> "gemini"
            "@ai-sdk/openai" -> "openai-responses"
            "@ai-sdk/openai-compatible" -> "openai-chat"
            else -> preset?.protocol ?: return@provider null
        }
        // Never copy auth, headers, query strings or provider-supplied request bodies.
        // Regional APIs can have the same name, so prefer an explicit directory endpoint.
        val endpoint = (p.str("api") ?: preset?.baseUrl)?.toHttpUrlOrNull() ?: return@provider null
        if (!endpoint.isHttps || endpoint.username.isNotEmpty() || endpoint.password.isNotEmpty() ||
            endpoint.query != null || endpoint.fragment != null || endpoint.host == "localhost") return@provider null
        val url = endpoint.toString().trimEnd('/')
        val name = (p.str("name") ?: id).takeIf(::validProfileDisplayName) ?: return@provider null
        val entries = p["models"] as? JsonObject ?: return@provider null
        val models = linkedMapOf<String, DiscoveredModel>()
        val details = linkedMapOf<String, CatalogDetails>()
        for ((key, item) in entries) {
            val m = item as? JsonObject ?: continue
            val mid = m.str("id") ?: key
            if (mid.isBlank() || mid.length > 256 || mid.any { it.isISOControl() } || m.str("status") == "deprecated") continue
            val modes = m["modalities"] as? JsonObject
            val output = modes?.get("output") as? JsonArray
            if (output != null && JsonPrimitive("text") !in output) continue
            val input = modes?.get("input") as? JsonArray
            val limit = m["limit"] as? JsonObject
            details[mid] = m.catalogDetails()
            models[mid] = DiscoveredModel(mid, m.str("name")?.takeIf(::validProfileDisplayName),
                limit?.number("context")?.takeIf { it in 1024..10_000_000 },
                limit?.number("output")?.takeIf { it > 0 }, input?.contains(JsonPrimitive("image")))
        }
        if (models.isEmpty()) null else CommunityProvider(id, name, url, protocol, models, preset, details)
    }.sortedBy { it.name.lowercase() }.also { require(it.isNotEmpty()) }
}

internal const val COMMUNITY_CACHE = "models-dev.json"
internal const val COMMUNITY_ASSET = "catalog/models-dev.bin"

internal enum class CatalogSource { BUNDLED, CACHED, ONLINE }
internal data class CommunityCatalog(
    val providers: List<CommunityProvider>, val source: CatalogSource, val updatedAt: Long? = null,
)

internal class CommunityModelDirectory(private val cache: File, private val bundled: () -> InputStream) {
    fun offline(): CommunityCatalog {
        if (cache.isFile && cache.length() in 1..16_777_216L) {
            try {
                return CommunityCatalog(communityProviders(cache.readText()), CatalogSource.CACHED, cache.lastModified())
            } catch (_: Exception) { /* fall back to the APK */ }
        }
        val providers = GZIPInputStream(bundled()).bufferedReader().use { communityProviders(it.readText()) }
        return CommunityCatalog(providers, CatalogSource.BUNDLED)
    }

    fun refresh(fetch: () -> String = UsagePricingCatalog.Companion::fetchDefaultModelsDevJson): CommunityCatalog {
        val raw = fetch()
        val parsed = communityProviders(raw)
        val pending = File.createTempFile("catalog", ".tmp", cache.parentFile)
        try {
            pending.writeText(raw)
            Files.move(pending.toPath(), cache.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
        return CommunityCatalog(parsed, CatalogSource.ONLINE, cache.lastModified())
    }
}
