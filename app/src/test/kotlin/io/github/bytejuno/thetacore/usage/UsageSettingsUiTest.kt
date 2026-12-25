package io.github.bytejuno.thetacore.usage

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
            val nowMs = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 3_600_000L
            val pricing = UsagePricingCatalog(dir)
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
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                ThetaTheme {
                    UsageSettingsContent(ledger = ledger, pricing = pricing, back = {})
                }
            }
            rule.waitForIdle()
            rule.onNodeWithTag(UsageUiKeys.SCREEN).assertIsDisplayed()
            rule.onNodeWithTag(UsageUiKeys.COST_SUMMARY).assertIsDisplayed()
            rule.onNodeWithText("gpt-4.1").assertIsDisplayed()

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
}
