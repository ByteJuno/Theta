package io.github.bytejuno.thetacore.plugin.market

import android.app.Application
import android.os.Looper
import io.github.bytejuno.thetacore.plugin.PluginManager
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class MarketStatsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun runOnMainLooper(block: suspend () -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val work = scope.async { block() }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!work.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.yield()
            }
            assertTrue("MarketStatsTest timed out", work.isCompleted)
            runBlocking { work.await() }
        } finally {
            scope.cancel()
        }
    }

    @Test fun derivesSiblingStatsUrl() {
        assertEquals(
            "https://bytejuno.github.io/theta-plugins/v1/stats.json",
            marketStatsUrl("https://bytejuno.github.io/theta-plugins/v1/index.json"),
        )
        assertEquals(
            "https://example.org/releases/stats.json?channel=stable",
            marketStatsUrl("https://example.org/releases/index.json?channel=stable"),
        )
        assertNull(marketStatsUrl("http://example.org/v1/index.json"))
    }

    @Test fun parsesValidStatsToleratesExtraFieldsAndClampsNegatives() {
        val raw = """
            {
              "schema": 1,
              "generatedAtEpochMs": 1798000000000,
              "futureField": "ignored",
              "plugins": {
                "io.example.a": {
                  "downloads": -5,
                  "stars": 42,
                  "latestPublishedAtEpochMs": 1797000000000,
                  "extraPluginField": true,
                  "versions": {
                    "3": { "downloads": 12, "publishedAtEpochMs": 1797000000000, "x": 1 }
                  }
                }
              }
            }
        """.trimIndent().toByteArray()
        val parsed = parseMarketStats(raw)
        assertEquals(1798000000000L, parsed.generatedAtEpochMs)
        val item = parsed.plugins.getValue("io.example.a")
        assertEquals(0L, item.downloads)
        assertEquals(42L, item.stars)
        assertEquals(1797000000000L, item.latestPublishedAtEpochMs)
        assertEquals(12L, item.versions.getValue(3L).downloads)
    }

    @Test fun rejectsUnsupportedSchemaAndOversizedPayload() {
        assertThrows(Exception::class.java) {
            parseMarketStats("""{"schema":2,"generatedAtEpochMs":1,"plugins":{}}""".toByteArray())
        }
        assertThrows(Exception::class.java) {
            parseMarketStats(ByteArray(MARKET_STATS_MAX_BYTES + 1))
        }
    }

    @Test fun formatsCountsDatesAndSortsDeterministically() {
        assertEquals("0", formatCompactCount(0))
        assertEquals("999", formatCompactCount(999))
        assertEquals("1.2k", formatCompactCount(1_240))
        assertEquals("12k", formatCompactCount(12_400))
        assertEquals("1.5M", formatCompactCount(1_520_000))
        assertEquals("15M", formatCompactCount(15_200_000))
        val sampleMs = 1_797_000_000_000L
        assertEquals(
            Instant.ofEpochMilli(sampleMs).atZone(ZoneId.systemDefault()).toLocalDate().toString(),
            formatMarketDate(sampleMs),
        )

        val f = MarketFixture()
        fun entry(id: String): MarketPluginEntry =
            f.verified(f.json(expires = Long.MAX_VALUE).replace("\"test.market\"", "\"$id\""))
                .index.entries.single()

        val e1 = entry("io.a")
        val e2 = entry("io.b")
        val e3 = entry("io.c")
        val stats = mapOf(
            "io.a" to MarketPluginStats(downloads = 10, stars = null, latestPublishedAtEpochMs = 3000L),
            "io.b" to MarketPluginStats(downloads = 50, stars = 5, latestPublishedAtEpochMs = 1000L),
            "io.c" to MarketPluginStats(downloads = 20, stars = null, latestPublishedAtEpochMs = 2000L),
        )
        assertEquals(listOf("io.a", "io.b", "io.c"), sortMarketEntries(listOf(e1, e2, e3), stats, MarketSortOrder.DEFAULT).map { it.id })
        assertEquals(listOf("io.b", "io.c", "io.a"), sortMarketEntries(listOf(e1, e2, e3), stats, MarketSortOrder.MOST_DOWNLOADED).map { it.id })
        assertEquals(listOf("io.a", "io.c", "io.b"), sortMarketEntries(listOf(e1, e2, e3), stats, MarketSortOrder.RECENTLY_UPDATED).map { it.id })
    }

    @Test fun refreshStatsCachesMergesExtrasDegradesSilentlyAndClearsOnConfigure() = runOnMainLooper {
        val primaryFix = MarketFixture()
        val extraFix = MarketFixture()
        val primaryUrl = "https://primary.example/v1/index.json"
        val primaryStatsUrl = "https://primary.example/v1/stats.json"
        val extraUrl = "https://extra.example/v1/index.json"
        val extraStatsUrl = "https://extra.example/v1/stats.json"
        val primarySource = MarketSource.parse(primaryUrl, Base64.getEncoder().encodeToString(primaryFix.key.public.encoded))!!
        val extraSource = MarketSource.parse(extraUrl, Base64.getEncoder().encodeToString(extraFix.key.public.encoded))!!

        val now = System.currentTimeMillis()
        val primaryRaw = primaryFix.json(expires = now + 100_000).replace("\"test.market\"", "\"test.primary\"").toByteArray()
        val primarySig = primaryFix.sign(primaryRaw)
        val extraRaw = extraFix.json(expires = now + 100_000).replace("\"test.market\"", "\"test.extra\"").toByteArray()
        val extraSig = extraFix.sign(extraRaw)

        val primaryStatsRaw = """
            {
              "schema": 1,
              "generatedAtEpochMs": $now,
              "plugins": {
                "test.primary": { "downloads": 120, "stars": null, "latestPublishedAtEpochMs": 2000, "versions": {} }
              }
            }
        """.trimIndent().toByteArray()
        val extraStatsRaw = """
            {
              "schema": 1,
              "generatedAtEpochMs": $now,
              "plugins": {
                "test.primary": { "iconBase64": "wrong", "downloads": 999, "stars": 99, "latestPublishedAtEpochMs": 9999, "versions": {} },
                "test.extra": { "iconBase64": "good", "downloads": 45, "stars": 7, "latestPublishedAtEpochMs": 3000, "versions": {} }
              }
            }
        """.trimIndent().toByteArray()

        var failStats = false
        val transport = MarketTransfer { url, dest, _ ->
            when (url) {
                primaryUrl -> dest.writeBytes(primaryRaw)
                "$primaryUrl.sig" -> dest.writeBytes(primarySig)
                extraUrl -> dest.writeBytes(extraRaw)
                "$extraUrl.sig" -> dest.writeBytes(extraSig)
                primaryStatsUrl -> if (failStats) throw IOException("404") else dest.writeBytes(primaryStatsRaw)
                extraStatsUrl -> if (failStats) throw IOException("404") else dest.writeBytes(extraStatsRaw)
                else -> throw IOException("unexpected url: $url")
            }
        }

        val manager = PluginManager(app)
        val catalog = MarketCatalog(app, manager, transport, defaultSource = primarySource)
        catalog.refresh(primarySource)
        assertNotNull(catalog.index)
        assertTrue(catalog.stats.isEmpty())

        catalog.addExtraSource(extraSource)
        catalog.refreshStats(primarySource)
        // Primary wins on duplicate plugin ID.
        assertEquals(120L, catalog.stats.getValue("test.primary").downloads)
        assertNull(catalog.stats.getValue("test.primary").stars)
        assertEquals(45L, catalog.stats.getValue("test.extra").downloads)
        assertEquals(7L, catalog.stats.getValue("test.extra").stars)

        assertNull(catalog.stats.getValue("test.primary").iconBase64)
        assertEquals("good", catalog.stats.getValue("test.extra").iconBase64)

        // Hydrate from disk cache offline on a fresh instance.
        val hydrated = MarketCatalog(app, manager, transport, defaultSource = primarySource)
        hydrated.hydrateCachedIndex()
        assertEquals(120L, hydrated.stats.getValue("test.primary").downloads)
        assertEquals(45L, hydrated.stats.getValue("test.extra").downloads)
        assertEquals("good", hydrated.stats.getValue("test.extra").iconBase64)
        assertNull(hydrated.stats.getValue("test.primary").iconBase64)

        // Corrupt / failed stats fetch never breaks index or sets failure.
        failStats = true
        catalog.refreshStats(primarySource)
        assertNotNull(catalog.index)
        assertNull(catalog.failure)
        assertEquals(120L, catalog.stats.getValue("test.primary").downloads)

        // Switching source clears stats.
        catalog.configure(extraSource)
        assertTrue(catalog.stats.isEmpty())
    }
}
