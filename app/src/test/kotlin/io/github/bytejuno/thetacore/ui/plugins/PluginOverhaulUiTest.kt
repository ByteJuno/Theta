package io.github.bytejuno.thetacore.ui.plugins

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.HostEnvironmentStatus
import io.github.bytejuno.thetacore.plugin.ManagedPlugin
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.PluginManifest
import io.github.bytejuno.thetacore.plugin.PluginRestorePolicy
import io.github.bytejuno.thetacore.plugin.PluginState
import io.github.bytejuno.thetacore.plugin.market.MarketFixture
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.plugin.market.MarketSource
import io.github.bytejuno.thetacore.plugin.market.searchableTexts
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class PluginOverhaulUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun marketDiscoverAllowsHookToCodeHybridUpgrade() {
        val fixture = MarketFixture()
        val source = MarketSource.parse(
            "https://example.org/index.json",
            Base64.getEncoder().encodeToString(fixture.key.public.encoded),
        )!!
        val index = fixture.verified(fixture.json(type = "code", expires = Long.MAX_VALUE)).index
        val installedHook = MarketInventoryItem(
            id = "test.market",
            name = "test.market",
            type = MarketPluginType.HOOK,
            version = 1L,
            previousVersion = null,
            enabled = true,
            canEnable = true,
        )
        var staged: Pair<String, Long>? = null
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val compose = ComposeView(activity)
            activity.setContentView(compose)
            compose.setContent {
                ThetaTheme {
                    MarketDiscoverContent(
                        source = source,
                        isCustomSource = true,
                        index = index,
                        loading = false,
                        failure = null,
                        inventory = listOf(installedHook),
                        notices = emptyList(),
                        reenable = {},
                        staging = false,
                        blocked = false,
                        error = null,
                        stage = { id, version -> staged = id to version },
                        cancel = {},
                        configure = {},
                        refresh = {},
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText(activity.getString(R.string.market_version_hybrid_upgrade, "1.0")).assertExists()
            rule.onNodeWithText(activity.getString(R.string.market_update)).performScrollTo().assertIsEnabled().performClick()
            assertEquals("test.market" to 1L, staged)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun scriptWorkbenchEmptyStateRendersCreateImportAndAskAi() {
        var created = 0
        var imported = 0
        var asked = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val compose = ComposeView(activity)
            activity.setContentView(compose)
            compose.setContent {
                ThetaTheme {
                    Column {
                        ScriptPluginsSection(
                            entries = emptyList(),
                            onToggle = {},
                            onRefresh = {},
                            onDelete = {},
                            showEmptyWorkbench = true,
                            onCreateScript = { created++ },
                            onImportScript = { imported++ },
                            onAskAiCreateScript = { asked++ },
                        )
                    }
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText(activity.getString(R.string.script_workbench_empty_title)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.script_workbench_new)).performClick()
            rule.onNodeWithText(activity.getString(R.string.script_workbench_import)).performClick()
            rule.onNodeWithText(activity.getString(R.string.script_workbench_ask_ai)).performClick()
            assertEquals(1, created)
            assertEquals(1, imported)
            assertEquals(1, asked)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun pluginsScreenShowsRestartBannerAndClickableDiagnosticsDialog() {
        var restarted = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val manager = PluginManager(activity)
            val pendingPlugin = ManagedPlugin(
                PluginManifest("sample.pending", "Pending", "1.0", 1, 2, "sample.Entry"),
                PluginState(enabled = false, pendingDelete = true),
            )
            manager.failures += "sample.pending: test failure line"
            val compose = ComposeView(activity)
            activity.setContentView(compose)
            compose.setContent {
                ThetaTheme {
                    PluginsScreen(
                        manager = manager,
                        onMarketStage = { _, _ -> },
                        plugins = listOf(pendingPlugin),
                        dataInventory = emptyList(),
                        failures = manager.failures,
                        rejectedIds = emptyList(),
                        restorePolicy = PluginRestorePolicy(false, false, emptySet()),
                        resumeRequested = false,
                        error = null,
                        recovery = false,
                        staging = false,
                        dataRecoveryBlocked = false,
                        hostEnvironment = HostEnvironmentStatus(),
                        onBack = {},
                        onResume = {},
                        onRefreshEnvironment = {},
                        onOpenAccessibility = {},
                        onTool = {},
                        onCancelReading = {},
                        onRetryCleanup = {},
                        onOpen = {},
                        onPick = {},
                        onPickData = {},
                        onOpenData = {},
                        onToggleData = {},
                        onUninstallData = {},
                        onToggle = {},
                        onUninstall = {},
                        onRollback = {},
                        onRemoveRejected = {},
                        onRestartApp = { restarted++ },
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText(activity.getString(R.string.plugin_restart_now)).performScrollTo().performClick()
            assertEquals(1, restarted)
            rule.onNodeWithText(activity.getString(R.string.plugin_diagnostics_tap_hint)).performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.plugin_diagnostics_title)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.plugin_diagnostics_clear)).performClick()
            rule.waitForIdle()
            assertEquals(0, manager.failures.size)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun marketDiscoverShowsChineseLocaleAndSearchesBothLanguages() {
        val fixture = MarketFixture()
        val source = MarketSource.parse(
            "https://example.org/index.json",
            Base64.getEncoder().encodeToString(fixture.key.public.encoded),
        )!!
        val index = fixture.verified(fixture.json(type = "code", expires = Long.MAX_VALUE)).index
        val stats = mapOf(
            "test.market" to io.github.bytejuno.thetacore.plugin.market.MarketPluginStats(
                downloads = 12,
                stars = 3,
                latestPublishedAtEpochMs = null,
                locales = mapOf(
                    "zh" to io.github.bytejuno.thetacore.plugin.LocalizedPluginText(
                        name = "测试插件中文名",
                        summary = "这是中文插件简介",
                    ),
                    "en" to io.github.bytejuno.thetacore.plugin.LocalizedPluginText(
                        name = "Sample English Name",
                        summary = "English plugin summary",
                    ),
                ),
            ),
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val compose = ComposeView(activity)
            activity.setContentView(compose)
            compose.setContent {
                ThetaTheme {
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
                        stats = stats,
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("这是中文插件简介").assertDoesNotExist()
            rule.onNodeWithText("测试插件中文名").performScrollTo().performClick()
            rule.onNodeWithText("这是中文插件简介").assertExists()
            rule.onNodeWithText("Sample English Name").assertDoesNotExist()
            // Search query matches English localized text even while Chinese is displayed.
            val entry = index.entries.single()
            assert(entry.searchableTexts(stats["test.market"]).any { it.contains("English plugin summary") })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun marketDiscoverShowsEnglishLocale() {
        val fixture = MarketFixture()
        val source = MarketSource.parse(
            "https://example.org/index.json",
            Base64.getEncoder().encodeToString(fixture.key.public.encoded),
        )!!
        val index = fixture.verified(fixture.json(type = "code", expires = Long.MAX_VALUE)).index
        val locales = mapOf(
            "zh" to io.github.bytejuno.thetacore.plugin.LocalizedPluginText(
                name = "中文名称",
                summary = "中文简介",
            ),
            "en" to io.github.bytejuno.thetacore.plugin.LocalizedPluginText(
                name = "Localized English Name",
                summary = "Localized English summary",
            ),
        )
        val stats = mapOf(
            "test.market" to io.github.bytejuno.thetacore.plugin.market.MarketPluginStats(
                downloads = 5,
                stars = null,
                latestPublishedAtEpochMs = null,
                locales = locales,
            ),
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val compose = ComposeView(activity)
            activity.setContentView(compose)
            compose.setContent {
                ThetaTheme {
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
                        stats = stats,
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("Localized English summary").assertDoesNotExist()
            rule.onNodeWithText("Localized English Name").performScrollTo().performClick()
            rule.onNodeWithText("Localized English summary").assertExists()
            rule.onNodeWithText("中文名称").assertDoesNotExist()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun codePackagesLocalizesNameAndReservesSummaryForMarket() {
        val locales = mapOf(
            "en" to io.github.bytejuno.thetacore.plugin.LocalizedPluginText(
                name = "Localized English Name",
                summary = "Localized English summary",
            ),
        )
        val plugin = ManagedPlugin(
            PluginManifest("test.market", "Raw Name", "1.0", 1, 2, "sample.Entry"),
            PluginState(enabled = true),
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val compose = ComposeView(activity)
            activity.setContentView(compose)
            compose.setContent {
                ThetaTheme {
                    Column {
                        CodePackages(
                            plugins = listOf(plugin),
                            hostEnvironment = HostEnvironmentStatus(),
                            onOpenAccessibility = {},
                            onToggle = {},
                            onUninstall = {},
                            onRollback = {},
                            onOpen = {},
                            marketLocales = mapOf("test.market" to locales),
                        )
                    }
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("Localized English Name").assertExists()
            rule.onNodeWithText("Localized English summary").assertDoesNotExist()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
