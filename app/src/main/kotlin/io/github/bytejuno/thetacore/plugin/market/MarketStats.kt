package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.plugin.LocalizedPluginText
import io.github.bytejuno.thetacore.plugin.PluginFailureReason
import io.github.bytejuno.thetacore.plugin.PluginPackageException
import io.github.bytejuno.thetacore.plugin.dataInteger
import io.github.bytejuno.thetacore.plugin.dataJson
import io.github.bytejuno.thetacore.plugin.dataRequire
import io.github.bytejuno.thetacore.plugin.parsePluginLocales
import io.github.bytejuno.thetacore.plugin.resolveLocalizedPluginText
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val MARKET_STATS_MAX_BYTES = 1 * 1024 * 1024
internal const val STATS_FILE_NAME = "stats.json"

private const val KEY_SCHEMA = "schema"
private const val KEY_GENERATED_AT = "generatedAtEpochMs"
private const val KEY_PLUGINS = "plugins"
private const val KEY_DOWNLOADS = "downloads"
private const val KEY_STARS = "stars"
private const val KEY_LATEST_PUBLISHED = "latestPublishedAtEpochMs"
private const val KEY_PUBLISHED_AT = "publishedAtEpochMs"
private const val KEY_VERSIONS = "versions"
private const val STATS_TEMP_PREFIX = "market-stats-"
private const val STATS_TEMP_SUFFIX = ".tmp"

internal data class MarketVersionStats(
    val downloads: Long,
    val publishedAtEpochMs: Long?,
)

internal fun MarketPluginEntry.localizedName(stats: MarketPluginStats?, locale: Locale): String =
    stats?.locales?.let { resolveLocalizedPluginText(it, locale)?.name } ?: name

internal fun MarketPluginEntry.localizedSummary(stats: MarketPluginStats?, locale: Locale): String =
    stats?.locales?.let { resolveLocalizedPluginText(it, locale)?.summary } ?: summary

internal fun MarketPluginEntry.searchableTexts(stats: MarketPluginStats?): List<String> = buildList {
    add(name)
    add(id)
    add(author)
    add(summary)
    stats?.locales?.values?.forEach { entry ->
        entry.name?.let(::add)
        entry.summary?.let(::add)
    }
}

internal data class MarketPluginStats(
    val downloads: Long,
    val stars: Long?,
    val latestPublishedAtEpochMs: Long?,
    val versions: Map<Long, MarketVersionStats> = emptyMap(),
    val iconBase64: String? = null,
    val locales: Map<String, LocalizedPluginText> = emptyMap(),
)

internal data class MarketStatsSnapshot(
    val generatedAtEpochMs: Long,
    val plugins: Map<String, MarketPluginStats>,
)

internal enum class MarketSortOrder {
    DEFAULT,
    MOST_DOWNLOADED,
    RECENTLY_UPDATED,
}

/** Derive the sibling stats.json URL for an index URL (e.g. .../v1/index.json -> .../v1/stats.json). */
internal fun marketStatsUrl(indexUrl: String): String? {
    val parsed = indexUrl.trim().toHttpUrlOrNull() ?: return null
    val lastIndex = parsed.pathSegments.lastIndex
    if (lastIndex < 0) return null
    val candidate = parsed.newBuilder()
        .setPathSegment(lastIndex, STATS_FILE_NAME)
        .build()
        .toString()
    return runCatching { marketUrl(candidate).toString() }.getOrNull()
}

/** Parse companion v1/stats.json using manual kotlinx.serialization.json (:app has no compiler plugin).
 * Unknown extra fields are intentionally tolerated for forward compatibility. */
internal fun parseMarketStats(bytes: ByteArray): MarketStatsSnapshot {
    dataRequire(bytes.size <= MARKET_STATS_MAX_BYTES, "Market stats exceed 1 MiB")
    val json = dataJson(bytes)
    dataRequire(dataInteger(json, KEY_SCHEMA) == 1L, "Unsupported market stats schema")
    val generated = dataInteger(json, KEY_GENERATED_AT).coerceAtLeast(0L)
    val pluginsObj = json[KEY_PLUGINS] as? JsonObject
        ?: throw PluginPackageException("Market stats missing plugins object")
    val plugins = linkedMapOf<String, MarketPluginStats>()
    for ((pluginId, element) in pluginsObj) {
        val item = element as? JsonObject ?: continue
        val downloads = optionalNonNegativeLong(item, KEY_DOWNLOADS) ?: 0L
        val stars = optionalNonNegativeLong(item, KEY_STARS)
        val latestPublished = optionalNonNegativeLong(item, KEY_LATEST_PUBLISHED)
        val versions = linkedMapOf<Long, MarketVersionStats>()
        val versionsObj = item[KEY_VERSIONS] as? JsonObject
        if (versionsObj != null) {
            for ((codeKey, vElem) in versionsObj) {
                val code = codeKey.toLongOrNull() ?: continue
                val vObj = vElem as? JsonObject ?: continue
                val vDownloads = optionalNonNegativeLong(vObj, KEY_DOWNLOADS) ?: 0L
                val vPublished = optionalNonNegativeLong(vObj, KEY_PUBLISHED_AT)
                versions[code] = MarketVersionStats(
                    downloads = vDownloads,
                    publishedAtEpochMs = vPublished,
                )
            }
        }
        plugins[pluginId] = MarketPluginStats(
            downloads = downloads,
            stars = stars,
            latestPublishedAtEpochMs = latestPublished,
            versions = versions,
            iconBase64 = (item["iconBase64"] as? JsonPrimitive)
                ?.takeIf { it.isString && it.content.length in 1..16384 }?.content,
            locales = parsePluginLocales(item["locales"], strict = false),
        )
    }
    return MarketStatsSnapshot(
        generatedAtEpochMs = generated,
        plugins = plugins,
    )
}

private fun optionalNonNegativeLong(obj: JsonObject, key: String): Long? {
    val element = obj[key] ?: return null
    if (element == JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val raw = primitive.longOrNull ?: return null
    return raw.coerceAtLeast(0L)
}

internal fun sortMarketEntries(
    entries: List<MarketPluginEntry>,
    stats: Map<String, MarketPluginStats>,
    sort: MarketSortOrder,
): List<MarketPluginEntry> = when (sort) {
    MarketSortOrder.DEFAULT -> entries
    MarketSortOrder.MOST_DOWNLOADED -> entries.sortedWith(
        compareByDescending<MarketPluginEntry> { stats[it.id]?.downloads ?: -1L }
            .thenByDescending { stats[it.id]?.latestPublishedAtEpochMs ?: -1L }
            .thenBy { it.id },
    )
    MarketSortOrder.RECENTLY_UPDATED -> entries.sortedWith(
        compareByDescending<MarketPluginEntry> { stats[it.id]?.latestPublishedAtEpochMs ?: -1L }
            .thenByDescending { stats[it.id]?.downloads ?: -1L }
            .thenBy { it.id },
    )
}

internal fun formatCompactCount(count: Long): String {
    val safe = count.coerceAtLeast(0L)
    return when {
        safe >= 10_000_000L -> String.format(Locale.US, "%dM", safe / 1_000_000L)
        safe >= 1_000_000L -> trimTrailingZero(String.format(Locale.US, "%.1f", safe / 1_000_000.0)) + "M"
        safe >= 10_000L -> String.format(Locale.US, "%dk", safe / 1_000L)
        safe >= 1_000L -> trimTrailingZero(String.format(Locale.US, "%.1f", safe / 1_000.0)) + "k"
        else -> safe.toString()
    }
}

private fun trimTrailingZero(formatted: String): String =
    if (formatted.endsWith(".0")) formatted.dropLast(2) else formatted

internal fun formatMarketDate(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs.coerceAtLeast(0L))
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .toString()

/** Best-effort bounded download of sibling stats.json. Always deletes its temporary file. */
internal suspend fun readMarketStats(
    source: MarketSource,
    cache: File,
    transport: MarketTransfer,
): ByteArray? = withContext(Dispatchers.IO) {
    val url = marketStatsUrl(source.url) ?: return@withContext null
    val file = File.createTempFile(STATS_TEMP_PREFIX, STATS_TEMP_SUFFIX, cache)
    try {
        transport.download(url, file, MARKET_STATS_MAX_BYTES.toLong())
        file.readBytes()
    } catch (tooLarge: MarketDownloadSizeException) {
        throw PluginPackageException("Market stats response too large", PluginFailureReason.UNKNOWN, tooLarge)
    } finally {
        Files.deleteIfExists(file.toPath())
    }
}
