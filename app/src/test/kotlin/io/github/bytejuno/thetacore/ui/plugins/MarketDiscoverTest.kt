package io.github.bytejuno.thetacore.ui.plugins

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.market.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class MarketDiscoverTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val fixture = MarketFixture()
    private val source = MarketSource.parse("https://example.org/index.json", Base64.getEncoder().encodeToString(fixture.key.public.encoded))!!
    private fun fixtureIndex(revoked: Boolean = false) = fixture.verified(fixture.json(expires = Long.MAX_VALUE, revoked = revoked)).index

    private fun gatewayIndex(type: String = "code", id: String = MarketFocus.MAGPIE.pluginId) =
        fixture.verified(fixture.json(type = type, expires = Long.MAX_VALUE)
            .replace("test.market", id).replace("Test", "Magpie AI Gateway")).index

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun focusedDiscoveryRequiresExplicitSelectionAndReturnsToOrdinarySearch() {
        var focus by mutableStateOf<MarketFocus?>(MarketFocus.MAGPIE)
        val gateway = gatewayIndex()
        val stages = mutableListOf<Pair<String, Long>>()
        render(content = {
            MarketDiscoverContent(source, true, gateway, false, null, emptyList(), emptyList(), {},
                false, false, null, { id, version -> stages.add(id to version) }, {}, {}, {},
                focus = focus, clearFocus = { focus = null })
        }) { activity ->
            rule.onNodeWithText("Magpie AI Gateway").performScrollTo().assertIsDisplayed()
            rule.onNode(hasSetTextAction()).assertDoesNotExist()
            assertTrue(stages.isEmpty())
            screenshot("zh-magpie-discover.png")
            rule.onNodeWithText(activity.getString(R.string.install)).performScrollTo().assertIsEnabled().performClick()
            assertEquals(listOf("io.github.bytejuno.theta.plugin.magpie" to 1L), stages)
            rule.onNodeWithText(activity.getString(R.string.market_show_all)).performScrollTo().performClick()
            rule.onNode(hasSetTextAction()).performTextInput("unrelated")
            rule.onNodeWithText(activity.getString(R.string.market_no_matches)).assertExists()
        }
    }

    @Test fun focusedDiscoveryIgnoresSimilarIdsAndNonCodeEntries() {
        val other = gatewayIndex(id = MarketFocus.MAGPIE.pluginId + ".other")
        val data = gatewayIndex(type = "data")
        var index by mutableStateOf(other)
        render(content = {
            MarketDiscoverContent(source, true, index, false, null, emptyList(), emptyList(), {},
                false, false, null, { _, _ -> error("unexpected selection") }, {}, {}, {}, focus = MarketFocus.MAGPIE)
        }) { activity ->
            for (candidate in listOf(other, data)) {
                rule.runOnIdle { index = candidate }
                rule.onNodeWithText(activity.getString(R.string.market_no_matches)).assertExists()
                rule.onNodeWithText(activity.getString(R.string.install)).assertDoesNotExist()
            }
        }
    }

    @Test fun introductionRechecksLiveOfferAndStagesOnlyOnce() {
        val live = gatewayIndex()
        var index by mutableStateOf<MarketIndex?>(live)
        val requests = mutableListOf<Pair<String, Long>>()
        render(content = {
            MarketDiscoverContent(source, true, index, false, null, emptyList(), emptyList(), {},
                false, false, null, { id, version -> requests += id to version }, {}, {}, {},
                cachedIndex = live, focus = MarketFocus.MAGPIE)
        }) { activity ->
            val title = activity.getString(R.string.plugin_page_intro)
            val install = activity.getString(R.string.install)
            rule.onNodeWithText("Magpie AI Gateway").performScrollTo().performClick()
            rule.onNodeWithText(title).assertIsDisplayed()
            rule.runOnIdle { index = null }
            rule.onAllNodesWithText(install).onLast().assertIsNotEnabled()
            rule.runOnIdle { index = live }
            rule.onAllNodesWithText(install).onLast().assertIsEnabled().performClick()
            rule.onNodeWithText(title).assertDoesNotExist()
            val entry = live.entries.first { MarketFocus.MAGPIE.matches(it) }
            assertEquals(listOf(entry.id to entry.versions.maxOf { it.versionCode }), requests)
        }
    }

    @Test fun focusedCachedListingCannotStartAnInstall() {
        val cached = gatewayIndex()
        render(content = {
            MarketDiscoverContent(source, true, null, false, null, emptyList(), emptyList(), {},
                false, false, null, { _, _ -> error("cache cannot install") }, {}, {}, {},
                cachedIndex = cached, focus = MarketFocus.MAGPIE)
        }) { activity ->
            rule.onNodeWithText("Magpie AI Gateway").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.install)).assertExists().assertIsNotEnabled()
        }
    }

    @Test fun scriptFilterOffersInstallAndInstalledZipOffersUpdate() {
        val scripts = fixture.verified(fixture.json(type = "script", expires = Long.MAX_VALUE)).index
        var index by mutableStateOf(scripts.copy(entries = scripts.entries + gatewayIndex().entries))
        var installed by mutableStateOf(false)
        var selection: Pair<String, Long>? = null
        render(content = {
            MarketDiscoverContent(source, true, index, false, null,
                if (installed) listOf(MarketInventoryItem("test.market", "Test", MarketPluginType.SCRIPT, 0, null, true, true)) else emptyList(),
                emptyList(), {}, false, false, null, { id, version -> selection = id to version }, {}, {}, {})
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.plugins_filter_code)).performClick()
            rule.onNodeWithText("Magpie AI Gateway").assertExists()
            rule.onNodeWithText("Test").assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.market_hook)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.market_script)).performClick()
            rule.onNodeWithText("Magpie AI Gateway").assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.install)).performScrollTo().assertIsEnabled().performClick()
            assertEquals("test.market" to 1L, selection)
            rule.runOnIdle { installed = true }
            rule.onNodeWithText(activity.getString(R.string.market_update)).performScrollTo().assertIsEnabled()
            rule.onNodeWithText(activity.getString(R.string.plugins_filter_code)).performScrollTo().performClick()
            rule.runOnIdle { index = scripts }
            rule.onNodeWithText(activity.getString(R.string.plugins_filter_all)).assertDoesNotExist()
            rule.onNodeWithText("Test").performScrollTo().assertIsDisplayed()
        }
    }

    @Test @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun scriptFilterUsesChineseResource() {
        val data = fixtureIndex()
        val index = data.copy(entries = data.entries + gatewayIndex("script").entries)
        render(content = {
            MarketDiscoverContent(source, true, index, false, null, emptyList(), emptyList(), {},
                false, false, null, { _, _ -> }, {}, {}, {})
        }) { activity ->
            assertEquals("脚本", activity.getString(R.string.market_script))
            rule.onNodeWithText(activity.getString(R.string.market_script)).performClick()
            rule.onNodeWithText("Magpie AI Gateway").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Test").assertDoesNotExist()
        }
    }

    @Test fun marketInventoryIncludesDisabledScriptPackagesButNotLocalScripts() {
        val zip = io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry(
            id = "test.market", namespace = "test.market", name = "Script", toolKey = "script/test.market/hello",
            description = "Test", path = "/scripts", interpreter = "sh", enabled = false,
            isZipPackage = true, version = "1.0", versionCode = 1,
        )
        val local = zip.copy(id = "local/hello", isZipPackage = false, versionCode = null)
        val item = marketInventory(emptyList(), emptyList(), false, scripts = listOf(zip, local)).single()
        assertEquals(MarketPluginType.SCRIPT, item.type)
        assertEquals(1L, item.version)
        assertFalse(item.enabled)
        assertTrue(item.canEnable)
        assertFalse(marketInventory(emptyList(), emptyList(), true, scripts = listOf(zip)).single().canEnable)
    }

    @Test fun scriptConfirmationShowsNoticeAndInstallsDirectly() {
        val zip = File.createTempFile("market-script-ui", ".zip")
        try {
            val bytes = fixture.scriptBundle()
            zip.writeBytes(bytes)
            val (entry, version) = fixture.verified(fixture.json(type = "script", digest = marketDigest(bytes)))
                .selection("test.market", 1, fixture.now)
            val confirmation = MarketConfirmation(entry, version) {}
            val staged = StagedScriptPlugin.stage(zip, confirmation)
            val session = io.github.bytejuno.thetacore.plugin.PluginImportSession().apply { marketConfirmation = confirmation }
            var acknowledged = false
            render(content = { MarketScriptConfirmation(staged, session, {}, { acknowledged = it }) }) { activity ->
                rule.onNodeWithText(activity.getString(R.string.market_authority_notice)).assertExists()
                rule.onNodeWithText(activity.getString(R.string.install)).assertIsEnabled()
                rule.onNodeWithText(activity.getString(R.string.plugin_install_technical_details)).performScrollTo().performClick()
                rule.onNodeWithText(
                    activity.getString(
                        R.string.market_script_confirm_metadata,
                        staged.manifest.id,
                        staged.manifest.version,
                        staged.manifest.versionCode,
                        confirmation.version.repositoryUrl,
                    ),
                ).assertExists()
                rule.onNodeWithText(activity.getString(R.string.install)).assertIsEnabled().performClick()
                assertTrue(acknowledged)
            }
        } finally { zip.delete() }
    }

    private fun render(dark: Boolean = false, content: @Composable (ComponentActivity) -> Unit, check: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, if (dark) 1.4f else 1f)) {
                    ThetaTheme(systemDark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column { content(activity) }
                    } }
                }
            }
            rule.waitForIdle()
            check(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun screenshot(name: String) {
        System.getenv("THETA_MARKET_UI_EVIDENCE")?.let { dir ->
            File(dir, name).outputStream().use {
                check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun verifiedListingSearchFiltersAndStaging() {
        val index = fixtureIndex()
        var selection: Pair<String, Long>? = null
        var staging by mutableStateOf(false)
        render(content = { MarketDiscoverContent(source, true, index, false, null, emptyList(), emptyList(), {}, staging, false, null,
            { id, version -> selection = id to version; staging = true }, { staging = false }, {}, {}) }) { activity ->
            fun node(key: Int) = rule.onNodeWithText(activity.getString(key))
            node(R.string.market_reviewed).assertDoesNotExist()
            screenshot("en-discover.png")
            rule.onNodeWithText("Test").performScrollTo().performClick()
            assertNull(selection)
            node(R.string.market_reviewed).assertExists()
            node(R.string.market_single).assertExists()
            rule.onNodeWithContentDescription(activity.getString(R.string.close)).performClick()
            node(R.string.market_reviewed).assertDoesNotExist()
            node(R.string.plugins_filter_code).assertDoesNotExist()
            node(R.string.plugins_filter_all).assertDoesNotExist()
            val search = rule.onNode(hasSetTextAction())
            search.performTextInput("missing")
            node(R.string.market_no_matches).assertExists()
            search.performTextReplacement("author")
            node(R.string.install).performScrollTo().performClick()
            assertEquals("test.market" to 1L, selection)
            node(R.string.cancel).assertIsDisplayed().performClick()
            node(R.string.market_downloading).assertDoesNotExist()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun revokedDisclosureAndManualReenableInChinese() {
        val index = fixtureIndex(true)
        val item = MarketInventoryItem("test.market", "Test", MarketPluginType.DATA, 1, null, false, true)
        val notice = DisabledMarketPlugin(item, "Withdrawn source")
        var disabled by mutableStateOf(true)
        render(true, { MarketDiscoverContent(source, true, index, false, null, listOf(item), if (disabled) listOf(notice) else emptyList(),
            { assertEquals(item, it); disabled = false }, false, false, null, { _, _ -> fail() }, {}, {}, {}) }) { activity ->
            val reenable = rule.onNodeWithText(activity.getString(R.string.market_reenable))
            reenable.assertIsDisplayed()
            screenshot("zh-dark-withdrawal.png")
            reenable.performClick().assertDoesNotExist()
            rule.onNodeWithText("已下架").performScrollTo().assertIsDisplayed().assertHasNoClickAction()
            rule.onNodeWithText(notice.reason).assertExists()
            rule.onNodeWithText("Test").performScrollTo().performClick()
            rule.onNodeWithText("已审查此版本的源码").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.install)).assertDoesNotExist()
        }
    }

    @Test fun expiredIndexDisablesInstallAndUpdate() {
        val index = fixture.verified().index
        var installed by mutableStateOf(false)
        render(content = { MarketDiscoverContent(source, true, index, false, null,
            if (installed) listOf(MarketInventoryItem("test.market", "Test", MarketPluginType.DATA, 0, null, true, true)) else emptyList(),
            emptyList(), {}, false, false, null, { _, _ -> fail() }, {}, {}, {}) }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.market_expired)).assertExists()
            rule.onNodeWithText("Install").performScrollTo().assertIsNotEnabled()
            rule.runOnIdle { installed = true }
            rule.onNodeWithText("Update").performScrollTo().assertIsNotEnabled()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun officialAndThirdPartyLabelsFollowSavedSelectionAndReset() {
        render(content = { activity ->
            val catalog = remember { MarketCatalog(activity, PluginManager(activity), MarketTransfer { _, _, _ ->
                throw java.io.IOException("offline fixture")
            }) }
            MarketDiscoverRoute(catalog, emptyList(), emptyList(), {}, false, false, null, { _, _ -> }, {})
        }) { activity ->
            fun node(key: Int) = rule.onNodeWithText(activity.getString(key))
            node(R.string.market_official).assertIsDisplayed()
            // Compose can be idle while the offline fixture is still running on Dispatchers.IO.
            rule.waitUntil(10_000) { node(R.string.market_network_failed).isDisplayed() }
            node(R.string.market_network_failed).assertIsDisplayed()
            screenshot("en-official.png")
            rule.onNodeWithContentDescription(activity.getString(R.string.market_configure)).performClick()
            node(R.string.market_reset_official).assertDoesNotExist()
            val fields = rule.onAllNodes(hasSetTextAction())
            fields[0].performTextReplacement(source.url)
            fields[1].performTextReplacement(source.key)
            node(R.string.market_use).performClick()
            node(R.string.market_custom).assertIsDisplayed()
            node(R.string.market_official).assertDoesNotExist()
            rule.onNodeWithContentDescription(activity.getString(R.string.market_configure)).performClick()
            node(R.string.market_reset_official).performScrollTo().performClick()
            node(R.string.market_official).assertIsDisplayed()
            node(R.string.market_custom).assertDoesNotExist()
        }
    }

    @Test fun customSourceNeedsHttpsAndValidPublicKey() {
        var saved: MarketSource? = null
        var editing by mutableStateOf(false)
        render(content = { activity ->
            TextButton(onClick = { editing = true }) { Text(activity.getString(R.string.market_configure)) }
            if (editing) MarketSourceDialog(null, false, true, { editing = false }, { saved = it; editing = false })
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.market_configure)).performClick()
            val fields = rule.onAllNodes(hasSetTextAction())
            val use = rule.onNodeWithText(activity.getString(R.string.market_use))
            fields[0].performTextInput("http://example.org/index.json")
            fields[1].performTextInput(source.key)
            use.assertIsNotEnabled()
            fields[0].performTextReplacement(source.url)
            fields[1].performTextReplacement("invalid")
            use.assertIsNotEnabled()
            fields[1].performTextReplacement(source.key)
            use.assertIsEnabled().performClick()
            assertEquals(source, saved)
            val attempts = mutableListOf<Intent>()
            val missing = object : ContextWrapper(activity) {
                override fun startActivity(intent: Intent) { attempts += intent; throw ActivityNotFoundException() }
            }
            assertFalse(openMarketLink(missing, "file:///report"))
            assertFalse(openMarketLink(missing, source.url))
            assertEquals(Intent.ACTION_VIEW, attempts.single().action)
            assertEquals(source.url, attempts.single().dataString)
        }
    }

    @Test @Config(qualifiers = "en-w400dp-h1200dp-mdpi")
    fun statsLiveInDetailsAndSortMenuReordersListings() {
        val raw = fixture.json(expires = Long.MAX_VALUE)
        val entryAlpha = fixture.verified(
            raw.replace("\"test.market\"", "\"io.alpha\"").replace("\"Test\"", "\"Alpha Pack\""),
        ).index.entries.single()
        val entryBeta = fixture.verified(
            raw.replace("\"test.market\"", "\"io.beta\"").replace("\"Test\"", "\"Beta Pack\""),
        ).index.entries.single()
        val index = MarketIndex(1, fixture.now, Long.MAX_VALUE, MarketReviewModel.SINGLE_MAINTAINER, listOf(entryAlpha, entryBeta))
        val updatedAlpha = 1_796_000_000_000L
        val updatedBeta = 1_797_000_000_000L
        val statsMap = mapOf(
            "io.alpha" to MarketPluginStats(downloads = 1200L, stars = 35L, latestPublishedAtEpochMs = updatedAlpha),
            "io.beta" to MarketPluginStats(downloads = 20L, stars = null, latestPublishedAtEpochMs = updatedBeta),
        )
        var showStats by mutableStateOf(false)
        render(content = {
            MarketDiscoverContent(
                source = source,
                isCustomSource = true,
                index = index,
                loading = false,
                failure = null,
                inventory = emptyList(),
                notices = emptyList(),
                reenable = {},
                staging = false,
                blocked = false,
                error = null,
                stage = { _, _ -> },
                cancel = {},
                configure = {},
                refresh = {},
                stats = if (showStats) statsMap else emptyMap(),
            )
        }) { activity ->
            fun sort() = rule.onNodeWithContentDescription(activity.getString(R.string.plugin_page_sort))
            fun close() = rule.onNodeWithContentDescription(activity.getString(R.string.close)).performClick()
            sort().assertDoesNotExist()
            rule.runOnIdle { showStats = true }
            rule.onNodeWithText(activity.getString(R.string.market_stats_downloads, "1.2k")).assertDoesNotExist()
            rule.onNodeWithText("Alpha Pack").performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.market_stats_downloads, "1.2k")).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.market_stats_stars, "35")).assertExists()
            close()
            rule.onNodeWithText("Beta Pack").performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.market_stats_updated, formatMarketDate(updatedBeta))).assertExists()
            close()
            sort().performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.market_sort_updated)).performClick()
            val betaTopUpdated = rule.onNodeWithText("Beta Pack").fetchSemanticsNode().boundsInRoot.top
            val alphaTopUpdated = rule.onNodeWithText("Alpha Pack").fetchSemanticsNode().boundsInRoot.top
            assertTrue("Expected Beta Pack before Alpha Pack when sorted by updated: $betaTopUpdated vs $alphaTopUpdated", betaTopUpdated < alphaTopUpdated)

            sort().performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.market_sort_downloads)).performClick()
            val alphaTopDownloads = rule.onNodeWithText("Alpha Pack").fetchSemanticsNode().boundsInRoot.top
            val betaTopDownloads = rule.onNodeWithText("Beta Pack").fetchSemanticsNode().boundsInRoot.top
            assertTrue("Expected Alpha Pack before Beta Pack when sorted by downloads: $alphaTopDownloads vs $betaTopDownloads", alphaTopDownloads < betaTopDownloads)
        }
    }

    @Test fun cachedIndexDisplaysReadOnlyWhileRefreshingAndHidesOnSignatureFailure() {
        val cached = fixtureIndex()
        var refreshing by mutableStateOf(true)
        var failure by mutableStateOf<Int?>(null)
        render(content = {
            MarketDiscoverContent(
                source = source,
                isCustomSource = false,
                index = null,
                loading = false,
                failure = failure,
                inventory = emptyList(),
                notices = emptyList(),
                reenable = {},
                staging = false,
                blocked = false,
                error = null,
                stage = { _, _ -> },
                cancel = {},
                configure = {},
                refresh = {},
                refreshing = refreshing,
                cachedIndex = cached,
            )
        }) { activity ->
            rule.onNodeWithText("Test").assertExists()
            rule.onNodeWithText(activity.getString(R.string.install)).assertExists().assertIsNotEnabled()
            rule.onNodeWithContentDescription(activity.getString(R.string.market_refresh)).assertIsNotEnabled()

            rule.runOnIdle {
                refreshing = false
                failure = R.string.market_signature_failed
            }
            rule.onNodeWithText("Test").assertDoesNotExist()
            rule.onNodeWithContentDescription(activity.getString(R.string.market_refresh)).assertIsEnabled()
        }
    }
}
