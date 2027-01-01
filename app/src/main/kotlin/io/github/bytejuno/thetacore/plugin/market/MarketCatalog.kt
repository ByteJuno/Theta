package io.github.bytejuno.thetacore.plugin.market

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject

internal const val OFFICIAL_MARKET_INDEX_URL = "https://bytejuno.github.io/theta-plugins/v1/index.json"
internal const val OFFICIAL_MARKET_PUBLIC_KEY_BASE64 = "MCowBQYDK2VwAyEALhC++sN7TzDG3v0xM2gjQ9cxPUyMRyosTXpQ0+nJDSU="
internal const val MAX_EXTRA_MARKET_SOURCES = 5

internal val OFFICIAL_MARKET_SOURCE = requireNotNull(MarketSource.parse(OFFICIAL_MARKET_INDEX_URL, OFFICIAL_MARKET_PUBLIC_KEY_BASE64))

private fun HttpUrl.signatureUrl(): HttpUrl = newBuilder().encodedPath(encodedPath + ".sig").build()

internal data class MarketSource(val url: String, val key: String) {
    fun publicKey(): ByteArray = Base64.getDecoder().decode(key)

    companion object {
        fun parse(url: String, key: String): MarketSource? = try {
            val address = marketUrl(url.trim())
            require(address.pathSegments.last().isNotEmpty() && key.length <= 256)
            // The transport validates the encoded URL, including the longer signature path.
            marketUrl(address.signatureUrl().toString())
            val bytes = Base64.getDecoder().decode(key.trim())
            require(isMarketPublicKey(bytes))
            MarketSource(address.toString(), Base64.getEncoder().encodeToString(bytes))
        } catch (_: Exception) { null }
    }
}

/** The companion .sig contains the raw detached signature. Both requests use the same
 * bounded, public-address-only transport as packages. No default URL or key is inferred. */
internal suspend fun readMarketIndex(source: MarketSource, cache: File, transport: MarketTransfer): Pair<ByteArray, ByteArray> =
    withContext(Dispatchers.IO) {
        val url = marketUrl(source.url)
        val signatureUrl = url.signatureUrl()
        suspend fun read(address: String, limit: Int, sizeFailure: PluginFailureReason = PluginFailureReason.UNKNOWN): ByteArray {
            val file = File.createTempFile("market-index-", ".tmp", cache)
            try {
                transport.download(address, file, limit.toLong())
                return file.readBytes()
            } catch (tooLarge: MarketDownloadSizeException) {
                throw PluginPackageException("Market index response too large", sizeFailure, tooLarge)
            } finally { java.nio.file.Files.delete(file.toPath()) }
        }
        read(source.url, MARKET_INDEX_MAX_BYTES) to read(signatureUrl.toString(), 64, PluginFailureReason.SIGNATURE_INVALID)
    }

private fun readExtraSourcesFromPrefs(prefs: android.content.SharedPreferences): List<MarketSource> {
    val raw = prefs.getString("extra_sources", null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        val result = mutableListOf<MarketSource>()
        val seen = mutableSetOf<String>()
        for (i in 0 until arr.length().coerceAtMost(MAX_EXTRA_MARKET_SOURCES)) {
            val obj = arr.optJSONObject(i) ?: continue
            val parsed = MarketSource.parse(obj.optString("url", ""), obj.optString("key", "")) ?: continue
            if (seen.add(parsed.url)) result += parsed
        }
        result
    }.getOrDefault(emptyList())
}

private fun verifyCachedIndexFiles(diskCacheDir: File, selection: MarketSource): MarketIndex? {
    val key = marketDigest(selection.url.toByteArray(Charsets.UTF_8))
    val jsonFile = File(diskCacheDir, "index-$key.json")
    val sigFile = File(diskCacheDir, "index-$key.json.sig")
    if (!jsonFile.isFile || !sigFile.isFile) return null
    val raw = runCatching { jsonFile.readBytes() }.getOrNull() ?: return null
    val sig = runCatching { sigFile.readBytes() }.getOrNull() ?: return null
    if (raw.size > MARKET_INDEX_MAX_BYTES || sig.size != 64) return null
    return runCatching {
        VerifiedMarketIndex.verify(
            raw = raw,
            signature = sig,
            trustedKeys = listOf(selection.publicKey()),
            now = System.currentTimeMillis(),
        ).index
    }.getOrNull()
}

private fun readCachedStatsFile(diskCacheDir: File, selection: MarketSource): MarketStatsSnapshot? {
    val key = marketDigest(selection.url.toByteArray(Charsets.UTF_8))
    val file = File(diskCacheDir, "stats-$key.json")
    if (!file.isFile) return null
    val raw = runCatching { file.readBytes() }.getOrNull() ?: return null
    if (raw.size > MARKET_STATS_MAX_BYTES) return null
    return runCatching { parseMarketStats(raw) }.getOrNull()
}

internal data class CachedMarketCompanion(
    val icons: Map<String, String> = emptyMap(),
    val locales: Map<String, Map<String, LocalizedPluginText>> = emptyMap(),
)

/**
 * Pure disk-only read of signature-owned cached market icons and localized text without
 * initializing [MarketCatalog]. Preserves lazy [MarketCatalog] initialization and makes zero network requests.
 */
internal fun loadCachedMarketCompanion(
    context: Context,
    defaultSource: MarketSource? = OFFICIAL_MARKET_SOURCE,
): CachedMarketCompanion = runCatching {
    val prefs = context.getSharedPreferences("market-source", Context.MODE_PRIVATE)
    val saved = prefs.all
    val isCustom = saved.containsKey("url") || saved.containsKey("key")
    val primary = if (isCustom) {
        MarketSource.parse((saved["url"] as? String).orEmpty(), (saved["key"] as? String).orEmpty())
    } else defaultSource
    primary ?: return@runCatching CachedMarketCompanion()
    val diskCacheDir = File(context.filesDir, "market-cache")
    val primaryIndex = verifyCachedIndexFiles(diskCacheDir, primary) ?: return@runCatching CachedMarketCompanion()
    val extras = readExtraSourcesFromPrefs(prefs)
    val extraIndexes = extras.mapNotNull { src -> verifyCachedIndexFiles(diskCacheDir, src)?.let { src to it } }
    val owners = primaryIndex.entries.associate { it.id to primary.url }.toMutableMap()
    extraIndexes.forEach { (src, idx) -> idx.entries.forEach { owners.putIfAbsent(it.id, src.url) } }
    val icons = linkedMapOf<String, String>()
    val locales = linkedMapOf<String, Map<String, LocalizedPluginText>>()
    (listOf(primary) + extraIndexes.map { it.first }).forEach { src ->
        val snapshot = readCachedStatsFile(diskCacheDir, src) ?: return@forEach
        snapshot.plugins.forEach { (id, value) ->
            if (owners[id] != src.url) return@forEach
            if (value.iconBase64 != null) icons[id] = value.iconBase64
            if (value.locales.isNotEmpty()) locales[id] = value.locales
        }
    }
    CachedMarketCompanion(icons = icons, locales = locales)
}.getOrDefault(CachedMarketCompanion())

/**
 * Pure disk-only read of signature-owned cached market icons without initializing [MarketCatalog].
 * Preserves lazy [MarketCatalog] initialization and makes zero network requests.
 */
internal fun loadCachedMarketIcons(
    context: Context,
    defaultSource: MarketSource? = OFFICIAL_MARKET_SOURCE,
): Map<String, String> = loadCachedMarketCompanion(context, defaultSource).icons

/** One catalog per manager, shared by all plugin screens.
 * - [index] is strictly fail-closed: cleared on refresh start and remains null on ANY refresh error
 *   so staging/installation can never reuse a failed, invalid, or expired index.
 * - [cachedIndex] holds the signature-verified read-only disk cache for instant offline browsing
 *   and Installed-tab update badges without making background network requests.
 * - Optional extra signed repositories overlay on top of the primary source (primary wins on ID collision).
 */
internal class MarketCatalog(
    context: Context,
    private val manager: PluginManager,
    private val transport: MarketTransfer = MarketHttp(),
    val defaultSource: MarketSource? = OFFICIAL_MARKET_SOURCE,
) {
    private val prefs = context.getSharedPreferences("market-source", Context.MODE_PRIVATE)
    private val cache = context.cacheDir
    private val diskCacheDir = File(context.filesDir, "market-cache")
    private val changes = Mutex()
    private val refreshes = Mutex()

    var isCustomSource by mutableStateOf(false)
        private set
    var source by mutableStateOf<MarketSource?>(null)
        private set
    var extraSources by mutableStateOf<List<MarketSource>>(emptyList())
        private set

    init {
        val saved = prefs.all
        isCustomSource = saved.containsKey("url") || saved.containsKey("key")
        source = if (isCustomSource) {
            MarketSource.parse((saved["url"] as? String).orEmpty(), (saved["key"] as? String).orEmpty())
        } else defaultSource
        extraSources = readSavedExtraSources()
    }

    var index by mutableStateOf<MarketIndex?>(null)
        private set
    var cachedIndex by mutableStateOf<MarketIndex?>(null)
        private set
    var stats by mutableStateOf<Map<String, MarketPluginStats>>(emptyMap())
        private set
    var loading by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var failure by mutableStateOf<Int?>(null)
        private set
    var extraSourceErrors by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    var revision by mutableStateOf(0L)
        private set

    @Volatile private var generation = 0L
    private var engine = source?.let(::engineFor)
    private var extraEngines: Map<String, MarketEngine> = emptyMap()
    private var entryOwnerEngines: Map<String, MarketEngine> = emptyMap()

    private fun readSavedExtraSources(): List<MarketSource> {
        val raw = prefs.getString("extra_sources", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val result = mutableListOf<MarketSource>()
            val seen = mutableSetOf<String>()
            for (i in 0 until arr.length().coerceAtMost(MAX_EXTRA_MARKET_SOURCES)) {
                val obj = arr.optJSONObject(i) ?: continue
                val parsed = MarketSource.parse(obj.optString("url", ""), obj.optString("key", "")) ?: continue
                if (seen.add(parsed.url)) result += parsed
            }
            result
        }.getOrDefault(emptyList())
    }

    private fun saveExtraSources(list: List<MarketSource>) {
        val arr = JSONArray()
        list.forEach { src ->
            arr.put(JSONObject().put("url", src.url).put("key", src.key))
        }
        prefs.edit().putString("extra_sources", arr.toString()).apply()
    }

    private fun engineFor(selection: MarketSource): MarketEngine {
        val identity = generation
        return manager.marketEngine(listOf(selection.publicKey()), officialSource = selection == OFFICIAL_MARKET_SOURCE) {
            generation == identity && index != null && !loading
        }
    }

    private fun cacheFiles(url: String): Pair<File, File> {
        val key = marketDigest(url.toByteArray(Charsets.UTF_8))
        return File(diskCacheDir, "index-$key.json") to File(diskCacheDir, "index-$key.json.sig")
    }

    private fun statsCacheFile(url: String): File {
        val key = marketDigest(url.toByteArray(Charsets.UTF_8))
        return File(diskCacheDir, "stats-$key.json")
    }

    private fun saveStatsDiskCache(url: String, raw: ByteArray) {
        runCatching {
            if (!diskCacheDir.isDirectory) diskCacheDir.mkdirs()
            atomicWrite(statsCacheFile(url), raw)
        }
    }

    private suspend fun readCachedStats(selection: MarketSource): MarketStatsSnapshot? =
        withContext(Dispatchers.IO) {
            val file = statsCacheFile(selection.url)
            if (!file.isFile) return@withContext null
            val raw = runCatching { file.readBytes() }.getOrNull() ?: return@withContext null
            if (raw.size > MARKET_STATS_MAX_BYTES) return@withContext null
            runCatching { parseMarketStats(raw) }.getOrNull()
        }

    // An unsigned companion may only supply artwork for its own signed entries.
    private var iconOwners = emptyMap<String, String>()

    private fun mergeStats(
        primary: Pair<String, MarketStatsSnapshot?>,
        extras: List<Pair<String, MarketStatsSnapshot?>>,
        owners: Map<String, String>,
    ): Map<String, MarketPluginStats> {
        val merged = linkedMapOf<String, MarketPluginStats>()
        (listOf(primary) + extras).forEach { (url, snapshot) ->
            snapshot?.plugins?.forEach { (id, value) ->
                if (id !in merged) merged[id] = value.copy(iconBase64 = null, locales = emptyMap())
                if (owners[id] == url) {
                    var current = merged.getValue(id)
                    if (value.iconBase64 != null) current = current.copy(iconBase64 = value.iconBase64)
                    if (value.locales.isNotEmpty()) current = current.copy(locales = value.locales)
                    merged[id] = current
                }
            }
        }
        return merged
    }

    private fun saveDiskCache(url: String, raw: ByteArray, signature: ByteArray) {
        runCatching {
            if (!diskCacheDir.isDirectory) diskCacheDir.mkdirs()
            val (jsonFile, sigFile) = cacheFiles(url)
            atomicWrite(jsonFile, raw)
            atomicWrite(sigFile, signature)
        }
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private suspend fun verifyCachedFiles(selection: MarketSource): MarketIndex? =
        withContext(Dispatchers.IO) {
            val (jsonFile, sigFile) = cacheFiles(selection.url)
            if (!jsonFile.isFile || !sigFile.isFile) return@withContext null
            val raw = runCatching { jsonFile.readBytes() }.getOrNull() ?: return@withContext null
            val sig = runCatching { sigFile.readBytes() }.getOrNull() ?: return@withContext null
            if (raw.size > MARKET_INDEX_MAX_BYTES || sig.size != 64) return@withContext null
            runCatching {
                VerifiedMarketIndex.verify(
                    raw = raw,
                    signature = sig,
                    trustedKeys = listOf(selection.publicKey()),
                    now = System.currentTimeMillis(),
                ).index
            }.getOrNull()
        }

    private fun mergeEntryLists(primary: MarketIndex, extras: List<MarketIndex>): MarketIndex {
        val merged = linkedMapOf<String, MarketPluginEntry>()
        primary.entries.forEach { merged[it.id] = it }
        extras.forEach { extra ->
            extra.entries.forEach { entry ->
                if (entry.id !in merged) merged[entry.id] = entry
            }
        }
        return primary.copy(entries = merged.values.sortedBy { it.id })
    }

    private fun mergeIndexes(
        primary: MarketIndex,
        primaryEngine: MarketEngine,
        extras: List<Pair<MarketIndex, MarketEngine>>,
    ): Pair<MarketIndex, Map<String, MarketEngine>> {
        val merged = linkedMapOf<String, MarketPluginEntry>()
        val owners = linkedMapOf<String, MarketEngine>()
        primary.entries.forEach { entry ->
            merged[entry.id] = entry
            owners[entry.id] = primaryEngine
        }
        extras.forEach { (extraIndex, extraEngine) ->
            extraIndex.entries.forEach { entry ->
                if (entry.id !in merged) {
                    merged[entry.id] = entry
                    owners[entry.id] = extraEngine
                }
            }
        }
        return primary.copy(entries = merged.values.sortedBy { it.id }) to owners
    }

    private fun mapFailure(error: Throwable): Int = when (error) {
        is TimeoutCancellationException, is IOException -> R.string.market_network_failed
        else -> when ((error as? PluginPackageException)?.reason) {
            PluginFailureReason.SIGNATURE_INVALID -> R.string.market_signature_failed
            PluginFailureReason.CONFIRMATION_EXPIRED -> R.string.market_expired
            else -> R.string.market_load_failed
        }
    }

    suspend fun configure(selection: MarketSource?) = withContext(NonCancellable) {
        // A confirmed edit survives leaving the route while an accepted revocation finishes.
        changes.withLock {
            val effective = selection ?: defaultSource
            if (effective == source && isCustomSource == (selection != null)) return@withLock
            prefs.edit().putString("url", selection?.url).putString("key", selection?.key).apply()
            generation++
            index = null
            cachedIndex = null
            stats = emptyMap()
            iconOwners = emptyMap()
            failure = null
            loading = false
            refreshing = false
            entryOwnerEngines = emptyMap()
            extraEngines = emptyMap()
            engine = effective?.let(::engineFor)
            source = effective
            isCustomSource = selection != null
        }
    }

    suspend fun addExtraSource(extra: MarketSource) = withContext(NonCancellable) {
        changes.withLock {
            if (extra.url == source?.url) return@withLock
            if (extraSources.any { it.url == extra.url }) return@withLock
            if (extraSources.size >= MAX_EXTRA_MARKET_SOURCES) return@withLock
            val updated = extraSources + extra
            extraSources = updated
            saveExtraSources(updated)
        }
        source?.let { refresh(it) }
    }

    suspend fun removeExtraSource(url: String) = withContext(NonCancellable) {
        changes.withLock {
            val updated = extraSources.filterNot { it.url == url }
            if (updated.size == extraSources.size) return@withLock
            extraSources = updated
            saveExtraSources(updated)
            extraEngines = extraEngines - url
            runCatching {
                val (j, s) = cacheFiles(url)
                j.delete()
                s.delete()
                statsCacheFile(url).delete()
            }
        }
        source?.let { refresh(it) }
    }

    /** Reads and verifies local disk cache only (ZERO network requests, safe on Installed tab). */
    suspend fun hydrateCachedIndex() {
        val activeSource = source ?: return
        val activeEngine = engine ?: return
        val primaryCached = verifyCachedFiles(activeSource) ?: return
        val extras = extraSources
        val extraCached = extras.mapNotNull { source -> verifyCachedFiles(source)?.let { source.url to it } }
        val owners = primaryCached.entries.associate { it.id to activeSource.url }.toMutableMap()
        extraCached.forEach { (url, cached) -> cached.entries.forEach { owners.putIfAbsent(it.id, url) } }
        val primaryStats = readCachedStats(activeSource)
        val extraStats = extras.map { it.url to readCachedStats(it) }
        val merged = mergeEntryLists(primaryCached, extraCached.map { it.second })
        val mergedStats = mergeStats(activeSource.url to primaryStats, extraStats, owners)
        changes.withLock {
            if (engine === activeEngine && extras == extraSources && index == null) {
                iconOwners = owners
                cachedIndex = merged
                stats = mergedStats
            }
        }
    }

    /** Best-effort companion stats.json fetch; never modifies index or failure state. */
    suspend fun refreshStats(selection: MarketSource) {
        val active = engine ?: return
        if (source != selection) return
        val snapshotExtras = extraSources
        val primaryStats = try {
            val raw = readMarketStats(selection, cache, transport)
            if (raw != null) {
                val parsed = withContext(Dispatchers.Default) { parseMarketStats(raw) }
                saveStatsDiskCache(selection.url, raw)
                parsed
            } else {
                readCachedStats(selection)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            readCachedStats(selection)
        }
        val extraStats = snapshotExtras.map { extra ->
            extra.url to try {
                val raw = readMarketStats(extra, cache, transport)
                if (raw != null) {
                    val parsed = withContext(Dispatchers.Default) { parseMarketStats(raw) }
                    saveStatsDiskCache(extra.url, raw)
                    parsed
                } else {
                    readCachedStats(extra)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                readCachedStats(extra)
            }
        }
        changes.withLock {
            if (engine === active && snapshotExtras == extraSources) {
                stats = mergeStats(selection.url to primaryStats, extraStats, iconOwners)
            }
        }
    }

    suspend fun refresh(selection: MarketSource) = refreshes.withLock {
        val active = engine ?: return@withLock
        if (source != selection) return@withLock
        val hadCache = cachedIndex != null
        // Fail-closed: live index is cleared on every refresh attempt until verified.
        // Mark loading/refreshing before disk hydration so cold-start never renders a blank idle frame.
        loading = !hadCache
        refreshing = true
        index = null
        failure = null
        try {
            if (!hadCache) {
                hydrateCachedIndex()
                loading = cachedIndex == null
            }
            val (raw, signature) = readMarketIndex(selection, cache, transport)
            val verifiedPrimary = withContext(Dispatchers.Default) { active.accept(raw, signature) }
            saveDiskCache(selection.url, raw, signature)

            val extraResults = mutableListOf<Pair<MarketIndex, MarketEngine>>()
            val extraErrors = linkedMapOf<String, Int>()
            val snapshotExtras = extraSources
            for (extra in snapshotExtras) {
                val extraEng = extraEngines[extra.url] ?: engineFor(extra).also {
                    extraEngines = extraEngines + (extra.url to it)
                }
                try {
                    val (eRaw, eSig) = readMarketIndex(extra, cache, transport)
                    val verifiedExtra = withContext(Dispatchers.Default) { extraEng.accept(eRaw, eSig) }
                    saveDiskCache(extra.url, eRaw, eSig)
                    extraResults += verifiedExtra to extraEng
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    extraErrors[extra.url] = mapFailure(error)
                }
            }

            changes.withLock {
                if (engine === active) {
                    val (merged, owners) = mergeIndexes(verifiedPrimary, active, extraResults)
                    index = merged
                    cachedIndex = merged
                    val sourceUrls = extraEngines.entries.associate { it.value to it.key } + (active to selection.url)
                    val nextOwners = owners.mapValues { sourceUrls[it.value].orEmpty() }
                    stats = stats.mapValues { (id, value) ->
                        if (nextOwners[id] == iconOwners[id]) value else value.copy(iconBase64 = null)
                    }
                    iconOwners = nextOwners
                    entryOwnerEngines = owners
                    extraSourceErrors = extraErrors
                    failure = null
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (error is TimeoutCancellationException) currentCoroutineContext().ensureActive()
            val mapped = mapFailure(error)
            if (engine === active) {
                index = null
                failure = mapped
                // Never preserve cached read-only display when signature/schema/expiry fails.
                if (mapped != R.string.market_network_failed) {
                    cachedIndex = null
                }
            }
        } finally {
            if (engine === active) {
                loading = false
                refreshing = false
            }
            revision++
        }
    }

    suspend fun stage(id: String, version: Long, session: PluginImportSession): MarketStage {
        val owner = entryOwnerEngines[id] ?: checkNotNull(engine)
        return owner.stage(id, version, session)
    }
}
