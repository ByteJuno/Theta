package io.github.bytejuno.thetacore.usage

import io.github.bytejuno.thetacore.agent.transport.SharedHttpClient
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer

internal data class PricingCatalogState(
    val custom: Map<String, ModelPrice> = emptyMap(),
    val synced: Map<String, ModelPrice> = emptyMap(),
    val syncedAtMs: Long? = null,
)

/**
 * Three-layer pricing resolver:
 * 1. Custom per-model override (exact provider+model, then wildcard model)
 * 2. Manually synced public pricing table (models.dev, cached locally)
 * 3. Built-in offline reference prices for major model families
 */
internal class UsagePricingCatalog(
    directory: File,
    private val fetchModelsDevJson: suspend () -> String = ::fetchDefaultModelsDevJson,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val customFile = File(directory, "usage-pricing-custom.json").canonicalFile
    private val syncedFile = File(directory, "usage-pricing-synced.json").canonicalFile
    private val lock = Any()
    private val syncMutex = Mutex()
    @Volatile private var lastFailureAtMs: Long? = null
    private val mutableState = MutableStateFlow(loadInitial())
    val state: StateFlow<PricingCatalogState> = mutableState.asStateFlow()
    private val mutableSyncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = mutableSyncing.asStateFlow()

    fun resolve(providerId: String?, modelId: String): ResolvedModelPrice? {
        val current = mutableState.value
        val trimmedModel = modelId.trim()
        if (trimmedModel.isEmpty()) return null
        val trimmedProvider = providerId?.trim()?.takeIf { it.isNotEmpty() }

        if (trimmedProvider != null) {
            current.custom[customKey(trimmedProvider, trimmedModel)]?.let {
                return ResolvedModelPrice(it, PriceSource.CUSTOM)
            }
        }
        current.custom[customKey(null, trimmedModel)]?.let {
            return ResolvedModelPrice(it, PriceSource.CUSTOM)
        }

        val normalized = normalizeModelId(trimmedModel)
        val lowered = trimmedModel.lowercase(Locale.ROOT)
        (current.synced[lowered] ?: current.synced[normalized])?.let {
            return ResolvedModelPrice(it, PriceSource.SYNCED)
        }
        resolveSyncedPrefix(current.synced, normalized)?.let {
            return ResolvedModelPrice(it, PriceSource.SYNCED)
        }

        resolveBuiltinPrice(normalized)?.let {
            return ResolvedModelPrice(it, PriceSource.BUILTIN)
        }
        return null
    }

    fun hasCustomOverride(providerId: String?, modelId: String): Boolean {
        val custom = mutableState.value.custom
        val trimmedProvider = providerId?.trim()?.takeIf { it.isNotEmpty() }
        return (trimmedProvider != null && customKey(trimmedProvider, modelId.trim()) in custom) ||
            customKey(null, modelId.trim()) in custom
    }

    fun referenceCatalog(snapshot: PricingCatalogState = mutableState.value): List<ReferencePriceCandidate> {
        val merged = linkedMapOf<String, ReferencePriceCandidate>()
        snapshot.synced.entries.forEach { (id, price) ->
            merged[id] = ReferencePriceCandidate(id, price, PriceSource.SYNCED)
        }
        BUILTIN_REFERENCE_PRICES.entries.forEach { (id, price) ->
            if (id !in merged) {
                merged[id] = ReferencePriceCandidate(id, price, PriceSource.BUILTIN)
            }
        }
        return merged.values.sortedBy { it.modelId }
    }

    fun saveCustomPrice(providerId: String?, modelId: String, price: ModelPrice) = synchronized(lock) {
        val next = mutableState.value.custom.toMutableMap()
        next[customKey(providerId, modelId)] = price
        writeCustomLocked(next)
        mutableState.value = mutableState.value.copy(custom = next)
    }

    fun clearCustomPrice(providerId: String?, modelId: String) = synchronized(lock) {
        val next = mutableState.value.custom.toMutableMap()
        val exactRemoved = next.remove(customKey(providerId, modelId)) != null
        val wildcardRemoved = if (!providerId.isNullOrBlank()) next.remove(customKey(null, modelId)) != null else false
        if (exactRemoved || wildcardRemoved) {
            writeCustomLocked(next)
            mutableState.value = mutableState.value.copy(custom = next)
        }
    }

    fun needsAutoSync(
        maxAgeMs: Long = DEFAULT_AUTO_SYNC_MAX_AGE_MS,
        failureCooldownMs: Long = DEFAULT_AUTO_SYNC_FAILURE_COOLDOWN_MS,
    ): Boolean {
        val currentNow = now()
        val lastFailure = lastFailureAtMs
        if (lastFailure != null && currentNow - lastFailure < failureCooldownMs) return false
        val syncedAt = mutableState.value.syncedAtMs ?: return true
        return currentNow - syncedAt >= maxAgeMs
    }

    suspend fun ensureAutoSynced(
        maxAgeMs: Long = DEFAULT_AUTO_SYNC_MAX_AGE_MS,
        failureCooldownMs: Long = DEFAULT_AUTO_SYNC_FAILURE_COOLDOWN_MS,
    ): Boolean {
        if (!needsAutoSync(maxAgeMs, failureCooldownMs)) return false
        return syncMutex.withLock {
            if (!needsAutoSync(maxAgeMs, failureCooldownMs)) return@withLock false
            mutableSyncing.value = true
            try {
                syncFromModelsDev()
                lastFailureAtMs = null
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                lastFailureAtMs = now()
                false
            } finally {
                mutableSyncing.value = false
            }
        }
    }

    suspend fun syncFromModelsDev(): SyncPricingResult {
        val raw = withContext(Dispatchers.IO) { fetchModelsDevJson() }
        val parsed = parseModelsDevCatalog(raw)
        require(parsed.isNotEmpty()) { "No pricing entries found in models.dev response" }
        val ts = now()
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                writeSyncedLocked(parsed, ts)
                mutableState.value = mutableState.value.copy(synced = parsed, syncedAtMs = ts)
            }
        }
        return SyncPricingResult(modelCount = parsed.size, syncedAtMs = ts)
    }

    private fun loadInitial(): PricingCatalogState = synchronized(lock) {
        val custom = readCustomLocked()
        val (synced, syncedAt) = readSyncedLocked()
        PricingCatalogState(custom = custom, synced = synced, syncedAtMs = syncedAt)
    }

    private fun readCustomLocked(): Map<String, ModelPrice> {
        if (!customFile.exists()) return emptyMap()
        return runCatching {
            val bytes = customFile.readBytes()
            if (bytes.size > MAX_PRICE_FILE_BYTES) return emptyMap()
            val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            if ((root["version"]?.jsonPrimitive?.intOrNull ?: 0) != FILE_VERSION) return emptyMap()
            val prices = root["prices"]?.jsonObject ?: return emptyMap()
            prices.entries.mapNotNull { (key, el) ->
                runCatching { key to decodePriceObject(el.jsonObject) }.getOrNull()
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun writeCustomLocked(custom: Map<String, ModelPrice>) {
        val payload = buildJsonObject {
            put("version", FILE_VERSION)
            put("prices", buildJsonObject {
                custom.toSortedMap().forEach { (key, price) ->
                    put(key, encodePriceObject(price))
                }
            })
        }
        atomicWrite(customFile, payload.toString().toByteArray(Charsets.UTF_8))
    }

    private fun readSyncedLocked(): Pair<Map<String, ModelPrice>, Long?> {
        if (!syncedFile.exists()) return emptyMap<String, ModelPrice>() to null
        return runCatching {
            val bytes = syncedFile.readBytes()
            if (bytes.size > MAX_SYNCED_CACHE_BYTES) return emptyMap<String, ModelPrice>() to null
            val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            if ((root["version"]?.jsonPrimitive?.intOrNull ?: 0) != FILE_VERSION) return emptyMap<String, ModelPrice>() to null
            val syncedAt = root["syncedAtMs"]?.jsonPrimitive?.longOrNull
            val prices = root["prices"]?.jsonObject ?: return emptyMap<String, ModelPrice>() to syncedAt
            val map = prices.entries.mapNotNull { (key, el) ->
                val arr = (el as? JsonArray) ?: return@mapNotNull null
                if (arr.size < 2) return@mapNotNull null
                val input = arr[0].jsonPrimitive.doubleOrNull ?: return@mapNotNull null
                val output = arr[1].jsonPrimitive.doubleOrNull ?: return@mapNotNull null
                val cacheRead = arr.getOrNull(2)?.jsonPrimitive?.doubleOrNull
                val cacheWrite = arr.getOrNull(3)?.jsonPrimitive?.doubleOrNull
                runCatching {
                    key to ModelPrice(input, output, cacheRead, cacheWrite, PriceCurrency.USD)
                }.getOrNull()
            }.toMap()
            map to syncedAt
        }.getOrDefault(emptyMap<String, ModelPrice>() to null)
    }

    private fun writeSyncedLocked(synced: Map<String, ModelPrice>, syncedAtMs: Long) {
        val cleaned = buildJsonObject {
            put("version", FILE_VERSION)
            put("syncedAtMs", syncedAtMs)
            put("prices", buildJsonObject {
                synced.toSortedMap().forEach { (key, price) ->
                    put(
                        key,
                        JsonArray(
                            buildList {
                                add(JsonPrimitive(price.inputPerMillion))
                                add(JsonPrimitive(price.outputPerMillion))
                                if (price.cacheReadPerMillion != null || price.cacheWritePerMillion != null) {
                                    add(price.cacheReadPerMillion?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
                                }
                                if (price.cacheWritePerMillion != null) {
                                    add(JsonPrimitive(price.cacheWritePerMillion))
                                }
                            },
                        ),
                    )
                }
            })
        }
        atomicWrite(syncedFile, cleaned.toString().toByteArray(Charsets.UTF_8))
    }

    private fun encodePriceObject(price: ModelPrice): JsonObject = buildJsonObject {
        put("input", price.inputPerMillion)
        put("output", price.outputPerMillion)
        price.cacheReadPerMillion?.let { put("cacheRead", it) }
        price.cacheWritePerMillion?.let { put("cacheWrite", it) }
        put("currency", price.currency.code)
    }

    private fun decodePriceObject(obj: JsonObject): ModelPrice = ModelPrice(
        inputPerMillion = obj["input"]!!.jsonPrimitive.doubleOrNull ?: 0.0,
        outputPerMillion = obj["output"]!!.jsonPrimitive.doubleOrNull ?: 0.0,
        cacheReadPerMillion = obj["cacheRead"]?.jsonPrimitive?.doubleOrNull,
        cacheWritePerMillion = obj["cacheWrite"]?.jsonPrimitive?.doubleOrNull,
        currency = obj["currency"]?.jsonPrimitive?.contentOrNull
            ?.let { code -> PriceCurrency.entries.firstOrNull { it.code.equals(code, ignoreCase = true) } }
            ?: PriceCurrency.USD,
    )

    companion object {
        internal const val DEFAULT_AUTO_SYNC_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        internal const val DEFAULT_AUTO_SYNC_FAILURE_COOLDOWN_MS = 15L * 60L * 1000L
        private const val FILE_VERSION = 1
        private const val MAX_PRICE_FILE_BYTES = 1_000_000
        private const val MAX_SYNCED_CACHE_BYTES = 4_000_000
        private const val MAX_MODELS_DEV_BYTES = 16L * 1024L * 1024L
        private const val MODELS_DEV_URL = "https://models.dev/api.json"

        private val PREFERRED_PROVIDERS = listOf(
            "openai",
            "anthropic",
            "google",
            "deepseek",
            "xai",
            "alibaba",
            "qwen",
            "zhipu",
            "moonshotai",
            "mistral",
            "cohere",
            "groq",
            "openrouter",
        )

        private val BUILTIN_REFERENCE_PRICES: Map<String, ModelPrice> = linkedMapOf(
            "gpt-5-mini" to ModelPrice(0.25, 2.0, cacheReadPerMillion = 0.025),
            "gpt-5-nano" to ModelPrice(0.05, 0.4, cacheReadPerMillion = 0.005),
            "gpt-5" to ModelPrice(1.25, 10.0, cacheReadPerMillion = 0.125),
            "gpt-4.1-mini" to ModelPrice(0.4, 1.6, cacheReadPerMillion = 0.1),
            "gpt-4.1-nano" to ModelPrice(0.1, 0.4, cacheReadPerMillion = 0.025),
            "gpt-4.1" to ModelPrice(2.0, 8.0, cacheReadPerMillion = 0.5),
            "gpt-4o-mini" to ModelPrice(0.15, 0.6, cacheReadPerMillion = 0.075),
            "gpt-4o" to ModelPrice(2.5, 10.0, cacheReadPerMillion = 1.25),
            "o3-mini" to ModelPrice(1.1, 4.4, cacheReadPerMillion = 0.55),
            "o3" to ModelPrice(2.0, 8.0, cacheReadPerMillion = 0.5),
            "o4-mini" to ModelPrice(1.1, 4.4, cacheReadPerMillion = 0.275),
            "claude-opus-4" to ModelPrice(15.0, 75.0, cacheReadPerMillion = 1.5, cacheWritePerMillion = 18.75),
            "claude-sonnet-4" to ModelPrice(3.0, 15.0, cacheReadPerMillion = 0.3, cacheWritePerMillion = 3.75),
            "claude-haiku-4" to ModelPrice(1.0, 5.0, cacheReadPerMillion = 0.1, cacheWritePerMillion = 1.25),
            "claude-3-7-sonnet" to ModelPrice(3.0, 15.0, cacheReadPerMillion = 0.3, cacheWritePerMillion = 3.75),
            "claude-3-5-sonnet" to ModelPrice(3.0, 15.0, cacheReadPerMillion = 0.3, cacheWritePerMillion = 3.75),
            "claude-3-5-haiku" to ModelPrice(0.8, 4.0, cacheReadPerMillion = 0.08, cacheWritePerMillion = 1.0),
            "gemini-2.5-flash-lite" to ModelPrice(0.1, 0.4, cacheReadPerMillion = 0.025),
            "gemini-2.5-flash" to ModelPrice(0.3, 2.5, cacheReadPerMillion = 0.075),
            "gemini-2.5-pro" to ModelPrice(1.25, 10.0, cacheReadPerMillion = 0.3125),
            "deepseek-reasoner" to ModelPrice(0.55, 2.19, cacheReadPerMillion = 0.14),
            "deepseek-chat" to ModelPrice(0.27, 1.1, cacheReadPerMillion = 0.07),
            "deepseek-r1" to ModelPrice(0.55, 2.19, cacheReadPerMillion = 0.14),
            "deepseek-v3" to ModelPrice(0.27, 1.1, cacheReadPerMillion = 0.07),
            "qwen-turbo" to ModelPrice(0.05, 0.2),
            "qwen-plus" to ModelPrice(0.4, 1.2),
            "qwen-max" to ModelPrice(1.6, 6.4),
            "qwen3" to ModelPrice(0.4, 1.6),
            "glm-4" to ModelPrice(0.5, 2.0),
            "kimi-k2" to ModelPrice(0.6, 2.5),
            "grok-4" to ModelPrice(3.0, 15.0, cacheReadPerMillion = 0.75),
            "grok-3-mini" to ModelPrice(0.3, 0.5, cacheReadPerMillion = 0.075),
            "grok-3" to ModelPrice(3.0, 15.0, cacheReadPerMillion = 0.75),
        )

        internal fun customKey(providerId: String?, modelId: String): String {
            val scope = providerId?.trim()?.takeIf { it.isNotEmpty() } ?: "*"
            return "$scope::${modelId.trim()}"
        }

        internal fun normalizeModelId(raw: String): String {
            val trimmed = raw.trim().lowercase(Locale.ROOT)
            val withoutVendor = trimmed.substringAfterLast('/')
            val withoutTag = withoutVendor.substringBefore(':')
            return withoutTag
                .replace(Regex("-\\d{4}-\\d{2}-\\d{2}$"), "")
                .replace(Regex("-\\d{8}$"), "")
                .trim()
        }

        private fun resolveSyncedPrefix(synced: Map<String, ModelPrice>, normalized: String): ModelPrice? {
            if (normalized.isEmpty()) return null
            val candidate = synced.entries
                .filter { (key, _) -> normalized == key || normalized.startsWith("$key-") || normalized.startsWith("$key.") }
                .maxByOrNull { it.key.length }
            return candidate?.value
        }

        internal fun resolveBuiltinPrice(normalized: String): ModelPrice? {
            if (normalized.isEmpty()) return null
            BUILTIN_REFERENCE_PRICES[normalized]?.let { return it }
            return BUILTIN_REFERENCE_PRICES.entries
                .filter { (prefix, _) -> normalized.startsWith("$prefix-") || normalized.startsWith("$prefix.") }
                .maxByOrNull { it.key.length }
                ?.value
        }

        internal fun extractModelHints(modelId: String): List<String> {
            val lowered = modelId.trim().lowercase(Locale.ROOT)
            if (lowered.isEmpty()) return emptyList()
            val rawParts = Regex("[a-z]+|\\d+").findAll(lowered).map { it.value }.toList()
            val hints = linkedSetOf<String>()
            rawParts.forEachIndexed { index, part ->
                if (part.length >= 2 && part[0].isLetter()) {
                    hints += part
                } else if (part.length == 1 && part[0].isLetter()) {
                    val next = rawParts.getOrNull(index + 1)
                    if (next != null && next[0].isDigit()) {
                        hints += "$part$next"
                    }
                }
            }
            return hints.toList()
        }

        internal fun searchReferencePrices(
            catalog: List<ReferencePriceCandidate>,
            query: String,
            targetModelId: String = "",
            limit: Int = 40,
        ): List<ReferencePriceCandidate> {
            if (catalog.isEmpty() || limit <= 0) return emptyList()
            val trimmed = query.trim().lowercase(Locale.ROOT)
            if (trimmed.isEmpty()) {
                val hints = extractModelHints(targetModelId)
                val normalizedTarget = normalizeModelId(targetModelId)
                return catalog.sortedWith(
                    compareByDescending<ReferencePriceCandidate> { cand ->
                        val id = cand.modelId
                        var score = 0
                        if (normalizedTarget.isNotEmpty() && (id == normalizedTarget || normalizedTarget.startsWith(id) || id.startsWith(normalizedTarget))) {
                            score += 100
                        }
                        hints.forEach { hint ->
                            if (id.contains(hint)) {
                                score += if (hint.length >= 4) 20 else 8
                            }
                        }
                        score
                    }
                        .thenBy { if (it.source == PriceSource.SYNCED) 0 else 1 }
                        .thenBy { it.modelId.length }
                        .thenBy { it.modelId },
                ).take(limit)
            }
            val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
            val matched = catalog.filter { cand ->
                tokens.all { token -> cand.modelId.contains(token, ignoreCase = true) }
            }
            return matched.sortedWith(
                compareBy<ReferencePriceCandidate> { cand ->
                    val id = cand.modelId
                    when {
                        id == trimmed -> 0
                        id.startsWith(trimmed) -> 1
                        tokens.all { token -> id.contains("-$token") || id.startsWith(token) || id.contains(".$token") } -> 2
                        else -> 3
                    }
                }
                    .thenBy { if (it.source == PriceSource.SYNCED) 0 else 1 }
                    .thenBy { it.modelId.length }
                    .thenBy { it.modelId },
            ).take(limit)
        }

        internal fun parseModelsDevCatalog(rawJson: String): Map<String, ModelPrice> {
            val root = Json.parseToJsonElement(rawJson).jsonObject
            val result = linkedMapOf<String, ModelPrice>()
            val providerIds = buildList {
                PREFERRED_PROVIDERS.forEach { if (it in root) add(it) }
                root.keys.sorted().forEach { if (it !in PREFERRED_PROVIDERS) add(it) }
            }
            for (providerId in providerIds) {
                val models = (root[providerId] as? JsonObject)?.get("models") as? JsonObject ?: continue
                for ((modelKey, modelEl) in models.entries) {
                    val obj = modelEl as? JsonObject ?: continue
                    val cost = obj["cost"] as? JsonObject ?: continue
                    val input = cost["input"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
                    val output = cost["output"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
                    val cacheRead = cost["cache_read"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 }
                    val cacheWrite = cost["cache_write"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 }
                    val price = ModelPrice(input, output, cacheRead, cacheWrite, PriceCurrency.USD)
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: modelKey
                    val normalizedId = normalizeModelId(id)
                    if (normalizedId.isNotEmpty() && normalizedId !in result) {
                        result[normalizedId] = price
                    }
                    val loweredKey = modelKey.trim().lowercase(Locale.ROOT).substringAfterLast('/').substringBefore(':')
                    if (loweredKey.isNotEmpty() && loweredKey !in result) {
                        result[loweredKey] = price
                    }
                }
            }
            return result
        }

        internal fun fetchDefaultModelsDevJson(): String {
            val client: OkHttpClient = SharedHttpClient.instance.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
            val request = Request.Builder()
                .url(MODELS_DEV_URL)
                .header("User-Agent", "Theta/Android")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                check(response.request.url.scheme == "https") { "HTTPS required" }
                check(response.isSuccessful) { "HTTP ${response.code}" }
                val body = response.body
                if (body.contentLength() > MAX_MODELS_DEV_BYTES) {
                    error("Pricing response exceeds limit")
                }
                val source = body.source()
                val buffer = Buffer()
                while (true) {
                    val read = source.read(buffer, minOf(16_384L, MAX_MODELS_DEV_BYTES + 1L - buffer.size))
                    check(buffer.size <= MAX_MODELS_DEV_BYTES) { "Pricing response exceeds limit" }
                    if (read == -1L) break
                }
                return buffer.readUtf8()
            }
        }

        internal fun atomicWrite(target: File, bytes: ByteArray) {
            val parent = target.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val tmp = File(parent, "${target.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }
    }
}
