package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.provider.openai.DiscoveredModel
import io.github.bytejuno.thetacore.usage.UsagePricingCatalog
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class CommunityProvider(
    val id: String, val name: String, val endpoint: String, val protocol: String,
    val models: Map<String, DiscoveredModel>, val preset: BuiltinProviderPreset?,
) {
    fun matches(query: String) = name.contains(query, true) || id.contains(query, true) ||
        endpoint.contains(query, true) || models.keys.any { it.contains(query, true) }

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
        for ((key, item) in entries) {
            val m = item as? JsonObject ?: continue
            val mid = m.str("id") ?: key
            if (mid.isBlank() || mid.length > 256 || mid.any { it.isISOControl() } || m.str("status") == "deprecated") continue
            val modes = m["modalities"] as? JsonObject
            val output = modes?.get("output") as? JsonArray
            if (output != null && JsonPrimitive("text") !in output) continue
            val input = modes?.get("input") as? JsonArray
            val limit = m["limit"] as? JsonObject
            models[mid] = DiscoveredModel(mid, m.str("name")?.takeIf(::validProfileDisplayName),
                limit?.number("context")?.takeIf { it in 1024..10_000_000 },
                limit?.number("output")?.takeIf { it > 0 }, input?.contains(JsonPrimitive("image")))
        }
        if (models.isEmpty()) null else CommunityProvider(id, name, url, protocol, models, preset)
    }.sortedBy { it.name.lowercase() }.also { require(it.isNotEmpty()) }
}

internal const val COMMUNITY_CACHE = "models-dev.json"
internal const val COMMUNITY_ASSET = "catalog/models-dev.bin"

internal class CommunityModelDirectory(private val cache: File, private val bundled: () -> InputStream) {
    fun offline(): List<CommunityProvider> {
        if (cache.isFile && cache.length() in 1..16_777_216L) {
            try { return communityProviders(cache.readText()) } catch (_: Exception) { /* fall back to the APK */ }
        }
        return GZIPInputStream(bundled()).bufferedReader().use { communityProviders(it.readText()) }
    }

    fun refresh(fetch: () -> String = UsagePricingCatalog.Companion::fetchDefaultModelsDevJson): List<CommunityProvider> {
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
        return parsed
    }
}
