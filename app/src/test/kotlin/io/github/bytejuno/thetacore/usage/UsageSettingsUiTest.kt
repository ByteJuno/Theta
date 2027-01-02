package io.github.bytejuno.thetacore.usage

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.tokenUsage
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w400dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class UsageSettingsUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun verifyUsageScreen(style: UiStyle) {
        val dir = Files.createTempDirectory("usage-ui-test").toFile()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val today = LocalDate.of(2026, 12, 25)
            val twoDaysAgo = today.minusDays(2)
            val nowMs = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 3_600_000L
            val twoDaysAgoMs = twoDaysAgo.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 3_600_000L
            val fakeModelsDev = """
                {
                  "openai": {
                    "models": {
                      "gpt-4.1": { "id": "gpt-4.1", "cost": { "input": 2.0, "output": 8.0, "cache_read": 0.5 } },
                      "gpt-6.3-astra": { "id": "gpt-6.3-astra", "cost": { "input": 8.0, "output": 40.0 } }
                    }
                  }
                }
            """.trimIndent()
            val pricing = UsagePricingCatalog(
                directory = dir,
                fetchModelsDevJson = { fakeModelsDev },
                now = { nowMs },
            )
            val ledger = UsageLedger(dir, now = { nowMs }, zoneId = { ZoneOffset.UTC })
            ledger.record(
                providerId = "openai",
                modelId = "gpt-4.1",
                protocol = "openai-chat",
                source = UsageSource.CHAT,
                sessionId = "s1",
                usage = tokenUsage(inputTokens = 1_000_000, outputTokens = 500_000, cacheReadTokens = 200_000),
                timestampMs = nowMs,
            )
            ledger.record(
                providerId = "openai",
                modelId = "gpt-6.3-astra",
                protocol = "openai-chat",
                source = UsageSource.CHAT,
                sessionId = "s2",
                usage = tokenUsage(inputTokens = 100_000, outputTokens = 50_000),
                timestampMs = twoDaysAgoMs,
            )
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                ThetaTheme {
                    UsageSettingsContent(ledger = ledger, pricing = pricing, back = {})
                }
            }
            rule.waitUntil(timeoutMillis = 5_000) { pricing.state.value.syncedAtMs != null }
            rule.waitForIdle()
            rule.onNodeWithTag(UsageUiKeys.SCREEN).assertIsDisplayed()
            rule.onNodeWithTag(UsageUiKeys.COST_SUMMARY).assertIsDisplayed()
            assertNotNull(pricing.state.value.syncedAtMs)
            assertEquals(PriceSource.SYNCED, pricing.resolve("openai", "gpt-6.3-astra")?.source)
            // Manual sync button should no longer exist
            rule.onNodeWithText("Sync public pricing").assertDoesNotExist()
            rule.onNodeWithText("gpt-4.1").performScrollTo().assertIsDisplayed()

            // Default selected trend day is latest day with usage (today = 1.5M)
            rule.onNodeWithTag(UsageUiKeys.TREND_DETAIL).performScrollTo()
            rule.onNode(
                hasText("1.5M") and hasAnyAncestor(hasTestTag(UsageUiKeys.TREND_DETAIL)),
                useUnmergedTree = true,
            ).assertIsDisplayed()

            // Tap twoDaysAgo bar -> detail panel switches to 150.0k and $2.80
            rule.onNodeWithTag(UsageUiKeys.trendBar(twoDaysAgo.toString()))
                .performScrollTo()
                .performClick()
            rule.waitForIdle()
            rule.onNode(
                hasText("150.0k") and hasAnyAncestor(hasTestTag(UsageUiKeys.TREND_DETAIL)),
                useUnmergedTree = true,
            ).assertIsDisplayed()
            rule.onNode(
                hasText("$2.80") and hasAnyAncestor(hasTestTag(UsageUiKeys.TREND_DETAIL)),
                useUnmergedTree = true,
            ).assertIsDisplayed()

            // Switch to Today tab and back to 7 days
            rule.onNodeWithText(activity.getString(R.string.usage_range_today)).performClick()
            rule.waitForIdle()
            rule.onNodeWithText(activity.getString(R.string.usage_range_7d)).performClick()
            rule.waitForIdle()

            // Open price sheet for gpt-4.1, switch to CNY, enter 10 / 20 and save
            rule.onNodeWithText("gpt-4.1").performScrollTo().performClick()
            rule.waitForIdle()
            rule.onNodeWithTag(UsageUiKeys.PRICE_SHEET).assertIsDisplayed()
            rule.onNodeWithText("CNY (¥)").performClick()
            val fields = rule.onAllNodes(hasSetTextAction())
            fields[0].performTextReplacement("10")
            fields[1].performTextReplacement("20")
            rule.onNodeWithText(activity.getString(R.string.chat_save)).performClick()
            rule.waitForIdle()

            assertEquals(PriceCurrency.CNY, pricing.resolve("openai", "gpt-4.1")!!.price.currency)
            assertEquals(PriceSource.CUSTOM, pricing.resolve("openai", "gpt-4.1")!!.source)

            // Clear usage data via confirmation dialog
            rule.onNodeWithTag(UsageUiKeys.CLEAR_BUTTON).performScrollTo().performClick()
            rule.waitForIdle()
            rule.onNodeWithText(activity.getString(R.string.usage_clear_confirm)).performClick()
            rule.waitForIdle()
            assertTrue(ledger.state.value.buckets.isEmpty())
            assertEquals(PriceSource.CUSTOM, pricing.resolve("openai", "gpt-4.1")!!.source)
        } finally {
            controller.pause().stop().destroy()
            dir.deleteRecursively()
        }
    }

    @Test fun hyperUsageScreenSupportsRangesPriceOverrideAndClear() = verifyUsageScreen(UiStyle.HYPER)

    @Test fun materialUsageScreenSupportsRangesPriceOverrideAndClear() = verifyUsageScreen(UiStyle.MATERIAL3)

    @Test fun hyperRestoresThePriceDraftWithoutWritingIt() = restorePriceDraft(UiStyle.HYPER)
    @Test fun materialRestoresThePriceDraftWithoutWritingIt() = restorePriceDraft(UiStyle.MATERIAL3)

    private fun restorePriceDraft(style: UiStyle) {
        val directory = Files.createTempDirectory("usage-draft").toFile()
        val pricing = UsagePricingCatalog(directory)
        val ledger = UsageLedger(directory)
        ledger.record("relay", "draft-model", "chat", UsageSource.CHAT, "session", tokenUsage(inputTokens = 12))
        fun launch(saved: Bundle? = null) = Robolectric.buildActivity(ComponentActivity::class.java).apply {
            if (saved == null) setup() else setup(saved)
            visible()
            val activity = get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply {
                id = android.R.id.custom
                setContent {
                    ThetaTheme {
                        UsageSettingsContent(ledger, pricing, back = {}, autoSyncPricing = false)
                    }
                }
            })
        }
        var controller = launch()
        try {
            rule.onNodeWithText("draft-model").performScrollTo().performClick()
            rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("13.25")
            rule.waitForIdle()
            val saved = Bundle()
            controller.pause().saveInstanceState(saved).stop().destroy()
            controller = launch(saved)
            rule.onNodeWithTag(UsageUiKeys.PRICE_SHEET).assertIsDisplayed()
            rule.onNodeWithText("13.25").performScrollTo().assertIsDisplayed()
            assertFalse(pricing.hasCustomOverride("relay", "draft-model"))
        } finally {
            controller.pause().stop().destroy()
            directory.deleteRecursively()
        }
    }

    @Test fun priceSheetAppliesReferenceModelWithMultiplierAndCnyConversion() {
        val dir = Files.createTempDirectory("usage-ref-ui-test").toFile()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val today = LocalDate.of(2026, 12, 25)
            val nowMs = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 3_600_000L
            val fakeModelsDev = """
                {
                  "deepseek": {
                    "models": {
                      "deepseek-chat": { "id": "deepseek-chat", "cost": { "input": 0.5, "output": 2.0, "cache_read": 0.1 } }
                    }
                  }
                }
            """.trimIndent()
            val pricing = UsagePricingCatalog(dir, fetchModelsDevJson = { fakeModelsDev }, now = { nowMs })
            val ledger = UsageLedger(dir, now = { nowMs }, zoneId = { ZoneOffset.UTC })
            ledger.record(
                providerId = "relay",
                modelId = "国内deepseek4.1flash",
                protocol = "openai-chat",
                source = UsageSource.CHAT,
                sessionId = "s1",
                usage = tokenUsage(inputTokens = 1_000_000, outputTokens = 1_000_000),
                timestampMs = nowMs,
            )
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                ThetaTheme {
                    UsageSettingsContent(ledger = ledger, pricing = pricing, back = {})
                }
            }
            rule.waitUntil(timeoutMillis = 5_000) { pricing.state.value.syncedAtMs != null }
            rule.waitForIdle()

            // Unpriced relay model appears; tap to edit price
            rule.onNodeWithText("国内deepseek4.1flash").performScrollTo().performClick()
            rule.waitForIdle()
            rule.onNodeWithText(activity.getString(R.string.usage_price_ref_row_title)).performClick()
            rule.waitForIdle()

            // Search for deepseek-chat, select it, set 0.5x multiplier and CNY with FX 7.2
            rule.onNode(
                hasSetTextAction() and (
                    hasTestTag(UsageUiKeys.PRICE_REFERENCE_SEARCH) or
                        hasAnyAncestor(hasTestTag(UsageUiKeys.PRICE_REFERENCE_SEARCH))
                    ),
            ).performTextReplacement("deepseek-chat")
            rule.waitForIdle()
            rule.onNodeWithTag(UsageUiKeys.priceReferenceRow("deepseek-chat"))
                .assert(hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assertIsNotSelected()
                .performScrollTo()
                .performClick()
                .assertIsSelected()
            rule.waitForIdle()
            rule.onNodeWithText("0.5×").performScrollTo().performClick()
            rule.onNodeWithText("CNY (¥)").performScrollTo().performClick()
            rule.waitForIdle()

            // Apply converted rates -> returns to edit form -> Save
            rule.onNodeWithTag(UsageUiKeys.PRICE_REFERENCE_APPLY).performClick()
            rule.waitForIdle()
            rule.onNodeWithText(activity.getString(R.string.chat_save)).performClick()
            rule.waitForIdle()

            val saved = pricing.resolve("relay", "国内deepseek4.1flash")
            assertNotNull(saved)
            assertEquals(PriceSource.CUSTOM, saved!!.source)
            assertEquals(PriceCurrency.CNY, saved.price.currency)
            // 0.5 * 0.5 * 7.2 = 1.8; 2.0 * 0.5 * 7.2 = 7.2; 0.1 * 0.5 * 7.2 = 0.36
            assertEquals(1.8, saved.price.inputPerMillion, 0.0001)
            assertEquals(7.2, saved.price.outputPerMillion, 0.0001)
            assertEquals(0.36, saved.price.cacheReadPerMillion!!, 0.0001)
        } finally {
            controller.pause().stop().destroy()
            dir.deleteRecursively()
        }
    }
}
