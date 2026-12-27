package io.github.bytejuno.thetacore.usage

import io.github.bytejuno.thetacore.agent.protocol.ChatRequest
import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.protocol.Events
import io.github.bytejuno.thetacore.agent.protocol.FinishReason
import io.github.bytejuno.thetacore.agent.protocol.ModelEvent
import io.github.bytejuno.thetacore.agent.protocol.ModelExecutionMode
import io.github.bytejuno.thetacore.agent.protocol.ModelProvider
import io.github.bytejuno.thetacore.agent.protocol.tokenUsage
import io.github.bytejuno.thetacore.agent.protocol.chatRequest
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageLedgerAndPricingTest {
    @Test
    fun protocolAwareCacheCostMathAvoidsDoubleCharging() {
        val price = ModelPrice(
            inputPerMillion = 10.0,
            outputPerMillion = 20.0,
            cacheReadPerMillion = 1.0,
            cacheWritePerMillion = 12.5,
            currency = PriceCurrency.USD,
        )
        // OpenAI/Gemini: inputTokens (1000) ALREADY includes cacheReadTokens (600)
        val openAiCost = calculateUsageCost(
            UsageCounters(requests = 1, inputTokens = 1_000_000, outputTokens = 500_000, cacheReadTokens = 600_000),
            protocol = "openai-chat",
            price = price,
        )
        // non-cached = 400k * $10 + 600k * $1 + 500k * $20 = 4 + 0.6 + 10 = $14.60
        assertEquals(14.60, openAiCost.amount, 0.0001)

        // Anthropic: inputTokens (400k) EXCLUDES cacheReadTokens (600k) and cacheWriteTokens (200k)
        val anthropicCost = calculateUsageCost(
            UsageCounters(
                requests = 1,
                inputTokens = 400_000,
                outputTokens = 500_000,
                cacheReadTokens = 600_000,
                cacheWriteTokens = 200_000,
            ),
            protocol = "anthropic",
            price = price,
        )
        // 400k * $10 + 600k * $1 + 200k * $12.5 + 500k * $20 = 4 + 0.6 + 2.5 + 10 = $17.10
        assertEquals(17.10, anthropicCost.amount, 0.0001)

        // Fallback when cacheReadPerMillion is null -> uses inputPerMillion
        val noCachePrice = ModelPrice(inputPerMillion = 2.0, outputPerMillion = 8.0)
        val fallbackCost = calculateUsageCost(
            UsageCounters(requests = 1, inputTokens = 1_000_000, outputTokens = 0, cacheReadTokens = 500_000),
            protocol = "openai-chat",
            price = noCachePrice,
        )
        assertEquals(2.0, fallbackCost.amount, 0.0001)

        // Free / subscription 0.0 price
        val freeCost = calculateUsageCost(
            UsageCounters(requests = 1, inputTokens = 1_000_000, outputTokens = 1_000_000),
            protocol = "openai-chat",
            price = ModelPrice(0.0, 0.0, currency = PriceCurrency.CNY),
        )
        assertEquals(0.0, freeCost.amount, 0.0)
        assertEquals("¥0.00", formatCurrencyAmount(freeCost))
        assertEquals("<$0.01", formatCurrencyAmount(CurrencyAmount(PriceCurrency.USD, 0.001)))
        assertEquals("$1.23", formatCurrencyAmount(CurrencyAmount(PriceCurrency.USD, 1.234)))
        assertEquals("¥4.56", formatCurrencyAmount(CurrencyAmount(PriceCurrency.CNY, 4.56)))
    }

    @Test
    fun threeLayerPricingPrecedenceAndModelsDevSyncPersist() = runBlocking {
        val dir = Files.createTempDirectory("usage-pricing-test").toFile()
        val fakeModelsDev = """
            {
              "reseller": {
                "models": {
                  "gpt-4.1": { "id": "gpt-4.1", "cost": { "input": 99.0, "output": 199.0 } }
                }
              },
              "openai": {
                "models": {
                  "gpt-4.1": { "id": "gpt-4.1", "cost": { "input": 2.0, "output": 8.0, "cache_read": 0.5 } },
                  "gpt-6.3-astra": { "id": "gpt-6.3-astra", "cost": { "input": 8.0, "output": 40.0, "cache_read": 0.4, "cache_write": 10.0 } }
                }
              }
            }
        """.trimIndent()
        try {
            val catalog = UsagePricingCatalog(dir, fetchModelsDevJson = { fakeModelsDev }, now = { 123_456L })
            // Built-in fallback before sync
            val builtin = catalog.resolve("p1", "openai/gpt-4.1-2025-04-14")
            assertNotNull(builtin)
            assertEquals(PriceSource.BUILTIN, builtin!!.source)
            assertNull(catalog.resolve("p1", "totally-unknown-custom-model"))

            // Manual sync prefers first-party openai over reseller
            val syncResult = catalog.syncFromModelsDev()
            assertTrue(syncResult.modelCount >= 2)
            assertEquals(123_456L, syncResult.syncedAtMs)

            val synced = catalog.resolve("p1", "openai/gpt-6.3-astra:latest")
            assertNotNull(synced)
            assertEquals(PriceSource.SYNCED, synced!!.source)
            assertEquals(8.0, synced.price.inputPerMillion, 0.0)
            assertEquals(0.4, synced.price.cacheReadPerMillion!!, 0.0)

            val canonical = catalog.resolve("p1", "gpt-4.1")
            assertEquals(PriceSource.SYNCED, canonical!!.source)
            assertEquals(2.0, canonical.price.inputPerMillion, 0.0)

            // Wildcard custom overrides synced
            catalog.saveCustomPrice(null, "gpt-4.1", ModelPrice(1.5, 6.0, currency = PriceCurrency.USD))
            assertEquals(PriceSource.CUSTOM, catalog.resolve("p1", "gpt-4.1")!!.source)
            assertEquals(1.5, catalog.resolve("p1", "gpt-4.1")!!.price.inputPerMillion, 0.0)

            // Exact provider custom overrides wildcard custom
            catalog.saveCustomPrice("p1", "gpt-4.1", ModelPrice(10.0, 40.0, currency = PriceCurrency.CNY))
            val exact = catalog.resolve("p1", "gpt-4.1")!!
            assertEquals(PriceSource.CUSTOM, exact.source)
            assertEquals(PriceCurrency.CNY, exact.price.currency)
            assertEquals(10.0, exact.price.inputPerMillion, 0.0)

            // Reload from disk preserves both custom and synced tables
            val reloaded = UsagePricingCatalog(dir)
            assertEquals(123_456L, reloaded.state.value.syncedAtMs)
            assertEquals(PriceCurrency.CNY, reloaded.resolve("p1", "gpt-4.1")!!.price.currency)
            assertEquals(PriceSource.SYNCED, reloaded.resolve("other", "gpt-6.3-astra")!!.source)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ledgerAggregatesAcrossRangesCurrenciesSourcesAndClearPreservesPricing() = runBlocking {
        val dir = Files.createTempDirectory("usage-ledger-test").toFile()
        val baseDay = LocalDate.of(2026, 12, 25)
        fun epochOf(day: LocalDate): Long = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 3_600_000L
        try {
            val pricing = UsagePricingCatalog(dir)
            pricing.saveCustomPrice("cn", "custom-cn", ModelPrice(10.0, 20.0, currency = PriceCurrency.CNY))
            val ledger = UsageLedger(dir, now = { epochOf(baseDay) }, zoneId = { ZoneOffset.UTC })

            // Today: gpt-4.1 (USD) chat + wakeup
            ledger.record("oa", "gpt-4.1", "openai-chat", UsageSource.CHAT, "s1",
                tokenUsage(inputTokens = 1_000_000, outputTokens = 250_000), epochOf(baseDay))
            ledger.record("oa", "gpt-4.1", "openai-chat", UsageSource.WAKEUP, "s1",
                tokenUsage(inputTokens = 500_000, outputTokens = 0), epochOf(baseDay))
            // 3 days ago: custom-cn (CNY) subagent
            ledger.record("cn", "custom-cn", "openai-chat", UsageSource.SUBAGENT, "s2",
                tokenUsage(inputTokens = 1_000_000, outputTokens = 0), epochOf(baseDay.minusDays(3)))
            // 15 days ago: unpriced model
            ledger.record("x", "mystery-model", "openai-chat", UsageSource.BACKGROUND, null,
                tokenUsage(inputTokens = 100_000, outputTokens = 100_000), epochOf(baseDay.minusDays(15)))

            val today = ledger.report(UsageRange.TODAY, pricing)
            assertEquals(1_750_000L, today.totals.totalTokens)
            assertEquals(2L, today.totals.requests)
            assertEquals(1, today.costsByCurrency.size)
            assertEquals(PriceCurrency.USD, today.costsByCurrency[0].currency)
            // 1.5M * $2 + 0.25M * $8 = $5.00
            assertEquals(5.0, today.costsByCurrency[0].amount, 0.0001)
            assertEquals(0, today.unpricedModelCount)

            val week = ledger.report(UsageRange.DAYS_7, pricing)
            assertEquals(7, week.trend.size)
            assertEquals(2, week.costsByCurrency.size)
            assertEquals(5.0, week.costsByCurrency.first { it.currency == PriceCurrency.USD }.amount, 0.0001)
            assertEquals(10.0, week.costsByCurrency.first { it.currency == PriceCurrency.CNY }.amount, 0.0001)

            val todayPoint = week.trend.last()
            assertEquals(baseDay.toString(), todayPoint.day)
            assertEquals(1_500_000L, todayPoint.counters.inputTokens)
            assertEquals(250_000L, todayPoint.counters.outputTokens)
            assertEquals(1, todayPoint.costs.size)
            assertEquals(5.0, todayPoint.costs[0].amount, 0.0001)

            val threeDaysAgoPoint = week.trend.first { it.day == baseDay.minusDays(3).toString() }
            assertEquals(1_000_000L, threeDaysAgoPoint.counters.inputTokens)
            assertEquals(0L, threeDaysAgoPoint.counters.outputTokens)
            assertEquals(1, threeDaysAgoPoint.costs.size)
            assertEquals(PriceCurrency.CNY, threeDaysAgoPoint.costs[0].currency)
            assertEquals(10.0, threeDaysAgoPoint.costs[0].amount, 0.0001)

            val month = ledger.report(UsageRange.DAYS_30, pricing)
            assertEquals(30, month.trend.size)
            assertEquals(1, month.unpricedModelCount)
            assertEquals(1_500_000L, ledger.sessionRecord("s1")!!.counters.inputTokens)

            // Reload preserves everything
            val reloaded = UsageLedger(dir, now = { epochOf(baseDay) }, zoneId = { ZoneOffset.UTC })
            assertEquals(2_950_000L, reloaded.report(UsageRange.ALL, pricing).totals.totalTokens)

            // clearAll wipes ledger but preserves pricing overrides
            reloaded.clearAll()
            assertTrue(reloaded.report(UsageRange.ALL, pricing).totals.isEmpty)
            assertEquals(PriceSource.CUSTOM, pricing.resolve("cn", "custom-cn")!!.source)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelTargetRecordingUsageCapturesLatestUsageOnce() = runBlocking {
        val dir = Files.createTempDirectory("usage-wrap-test").toFile()
        try {
            val ledger = UsageLedger(dir)
            val fakeProvider = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    emit(Events.started("r1", request.model))
                    emit(Events.usage(tokenUsage(inputTokens = 100, outputTokens = 10)))
                    emit(Events.usage(tokenUsage(inputTokens = 100, outputTokens = 50)))
                    emit(Events.finished(FinishReason.STOP))
                }
            }
            val target = ModelTarget("t", fakeProvider, Credentials { "k" })
                .recordingUsage(ledger, "openai", "gpt-4.1", "openai-chat", UsageSource.CHAT, "sess-1")
            target.provider.chat(chatRequest("gpt-4.1") {}, target.credentials).collect()
            val rec = ledger.sessionRecord("sess-1")!!
            assertEquals(1L, rec.counters.requests)
            assertEquals(100L, rec.counters.inputTokens)
            assertEquals(50L, rec.counters.outputTokens)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoSyncFetchesWhenStaleSkipsWithinTtlDeduplicatesAndRespectsFailureCooldown() = runBlocking {
        val dir = Files.createTempDirectory("usage-autosync-test").toFile()
        var currentNow = 1_000_000L
        val calls = AtomicInteger(0)
        var shouldFail = false
        val fakeJson = """
            {
              "openai": {
                "models": {
                  "gpt-4.1": { "id": "gpt-4.1", "cost": { "input": 2.0, "output": 8.0 } }
                }
              }
            }
        """.trimIndent()
        try {
            val catalog = UsagePricingCatalog(
                directory = dir,
                fetchModelsDevJson = {
                    calls.incrementAndGet()
                    delay(40)
                    if (shouldFail) error("offline")
                    fakeJson
                },
                now = { currentNow },
            )
            // Never synced -> concurrent calls deduplicate to 1 fetch
            val results = listOf(
                async { catalog.ensureAutoSynced() },
                async { catalog.ensureAutoSynced() },
            ).awaitAll()
            assertEquals(1, calls.get())
            assertEquals(1, results.count { it })
            assertEquals(currentNow, catalog.state.value.syncedAtMs)

            // Fresh within 24h TTL -> skips fetch
            currentNow += 60_000L
            assertFalse(catalog.ensureAutoSynced())
            assertEquals(1, calls.get())

            // Past 24h TTL, simulate failure -> enters cooldown
            currentNow += UsagePricingCatalog.DEFAULT_AUTO_SYNC_MAX_AGE_MS
            shouldFail = true
            assertFalse(catalog.ensureAutoSynced())
            assertEquals(2, calls.get())

            // Within 15m cooldown -> skips retry
            currentNow += 60_000L
            assertFalse(catalog.ensureAutoSynced())
            assertEquals(2, calls.get())

            // After cooldown expires -> retries and succeeds
            currentNow += UsagePricingCatalog.DEFAULT_AUTO_SYNC_FAILURE_COOLDOWN_MS
            shouldFail = false
            assertTrue(catalog.ensureAutoSynced())
            assertEquals(3, calls.get())
            assertEquals(currentNow, catalog.state.value.syncedAtMs)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun referenceCatalogSearchHintsAndScaleWithMultiplierAndFx() = runBlocking {
        val dir = Files.createTempDirectory("usage-ref-test").toFile()
        val fakeJson = """
            {
              "deepseek": {
                "models": {
                  "deepseek-chat": { "id": "deepseek-chat", "cost": { "input": 0.28, "output": 1.12, "cache_read": 0.07 } }
                }
              },
              "anthropic": {
                "models": {
                  "claude-sonnet-4": { "id": "claude-sonnet-4", "cost": { "input": 3.0, "output": 15.0, "cache_read": 0.3, "cache_write": 3.75 } }
                }
              }
            }
        """.trimIndent()
        try {
            val catalog = UsagePricingCatalog(dir, fetchModelsDevJson = { fakeJson }, now = { 1_000L })
            catalog.syncFromModelsDev()
            val all = catalog.referenceCatalog()
            // Synced entries override builtin with SYNCED source
            val ds = all.first { it.modelId == "deepseek-chat" }
            assertEquals(PriceSource.SYNCED, ds.source)
            assertEquals(0.28, ds.price.inputPerMillion, 0.0)

            // Chinese relay alias like "国内deepseek4.1flash" surfaces deepseek models first when query is empty
            val suggested = UsagePricingCatalog.searchReferencePrices(all, "", targetModelId = "国内deepseek4.1flash")
            assertTrue(suggested.first().modelId.contains("deepseek"))

            // Explicit multi-token search narrows accurately
            val claudeMatches = UsagePricingCatalog.searchReferencePrices(all, "claude sonnet")
            assertTrue(claudeMatches.isNotEmpty())
            assertTrue(claudeMatches.all { it.modelId.contains("claude") && it.modelId.contains("sonnet") })

            // Scale USD -> CNY with 0.5x multiplier and 7.2 FX rate (no floating-point tail noise)
            val scaledCny = scaleModelPrice(
                base = ds.price,
                multiplier = 0.5,
                targetCurrency = PriceCurrency.CNY,
                usdToCnyRate = 7.2,
            )
            assertEquals(PriceCurrency.CNY, scaledCny.currency)
            assertEquals(1.008, scaledCny.inputPerMillion, 0.000001)
            assertEquals(4.032, scaledCny.outputPerMillion, 0.000001)
            assertEquals(0.252, scaledCny.cacheReadPerMillion!!, 0.000001)
            assertNull(scaledCny.cacheWritePerMillion)

            // 1:1 RMB relay site (fx = 1.0, multiplier = 2.0)
            val oneToOne = scaleModelPrice(
                base = ModelPrice(3.0, 15.0, cacheReadPerMillion = 0.3, cacheWritePerMillion = 3.75),
                multiplier = 2.0,
                targetCurrency = PriceCurrency.CNY,
                usdToCnyRate = 1.0,
            )
            assertEquals(6.0, oneToOne.inputPerMillion, 0.0)
            assertEquals(30.0, oneToOne.outputPerMillion, 0.0)
            assertEquals(0.6, oneToOne.cacheReadPerMillion!!, 0.0)
            assertEquals(7.5, oneToOne.cacheWritePerMillion!!, 0.0)
        } finally {
            dir.deleteRecursively()
        }
    }
}
