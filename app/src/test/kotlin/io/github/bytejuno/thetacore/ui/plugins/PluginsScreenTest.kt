package io.github.bytejuno.thetacore.ui.plugins

import android.app.Application
import androidx.compose.foundation.ScrollState
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.ui.theme.*
import kotlinx.coroutines.runBlocking
import org.robolectric.annotation.GraphicsMode
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class PluginsScreenTest {
    @get:Rule val composeRule = createEmptyComposeRule()
    private fun withScreen(staging: Boolean = false, safe: Boolean = false, fontScale: Float = 1f,
        dark: Boolean = false, style: UiStyle = UiStyle.MATERIAL3, populated: Boolean = false, busy: Boolean = false,
        data: ManagedDataRecord? = null, environment: HostEnvironmentStatus = HostEnvironmentStatus(), block: Screen.() -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val compose = ComposeView(activity)
            activity.setContentView(compose)
            val screen = Screen(compose, composeRule)
            val plugins = if (populated) listOf(ManagedPlugin(
                PluginManifest("sample.plugin", "Fixture", "1.0", 1, 1, "sample.Entry"), PluginState()).apply { canRollback = true; busy(busy) }) else emptyList()
            val manager = PluginManager(activity)
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    ThetaTheme(systemDark = dark) {
                        screen.style = LocalThetaThemeTokens.current.uiStyle
                        PluginsScreen(manager, { _, _ -> }, plugins, listOfNotNull(data), emptyList(), listOf("rejected.plugin").filter { safe },
                            PluginRestorePolicy(safe, safe, if (safe) setOf("suspect.plugin") else emptySet()), false,
                            null, safe, staging, safe, environment,
                            onBack = { screen.back++ }, onResume = { screen.resume++ },
                            onRefreshEnvironment = { screen.refresh++ }, onOpenAccessibility = { screen.accessibility++ },
                            onTool = {}, onCancelReading = { screen.cancel++ }, onRetryCleanup = { screen.cleanup++ },
                            onOpen = {}, onPick = { screen.codeImports++ }, onPickData = { screen.dataImports++ },
                            onOpenData = {}, onToggleData = { screen.dataToggles++ }, onUninstallData = { screen.dataRemovals++ }, onToggle = { screen.toggles++ },
                            onUninstall = { screen.removals++ }, onRollback = { screen.rollbacks++ }, onRemoveRejected = { screen.rejected++ }, scrollState = screen.scroll)
                    }
                }
            }
            composeRule.waitUntil { screen.style == style }
            screen.settle()
            screen.block()
        } finally { controller.pause().stop().destroy() }
    }

    private class Screen(val view: ComposeView, val rule: ComposeTestRule) {
        var style: UiStyle? = null
        val scroll = ScrollState(0)
        var back = 0; var resume = 0; var refresh = 0; var accessibility = 0; var cancel = 0
        var removals = 0; var rollbacks = 0; var dataToggles = 0; var dataRemovals = 0
        var cleanup = 0; var codeImports = 0; var dataImports = 0; var toggles = 0; var rejected = 0
        fun settle() {
            rule.mainClock.advanceTimeBy(160)
            rule.waitForIdle()
        }
        private fun owner(view: View): SemanticsOwner? {
            view.javaClass.methods.firstOrNull { it.name == "getSemanticsOwner" && it.parameterCount == 0 }?.let {
                return it.invoke(view) as SemanticsOwner
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) owner(view.getChildAt(index))?.let { return it }
            return null
        }
        private fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
        fun nodes(merged: Boolean = false): List<SemanticsNode> = descendants(if (merged)
            requireNotNull(owner(view)).rootSemanticsNode else requireNotNull(owner(view)).unmergedRootSemanticsNode)
        fun text(id: Int) = view.context.getString(id)
        fun matches(label: String, merged: Boolean = false) = nodes(merged).filter {
            it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
        }
        fun count(id: Int) = matches(text(id)).size
        fun click(id: Int) = click(text(id))
        fun click(label: String) {
            // Accessibility exports only visible merged controls. Bring the target into view first.
            val target = matches(label).single()
            scroll.dispatchRawDelta(target.positionInRoot.y - 160f)
            settle()
            check(matches(label, true).isNotEmpty()) { "Missing control after scroll: $label" }
            val action = matches(label, true).single().config[SemanticsActions.OnClick].action
            assertTrue(requireNotNull(action).invoke())
            settle()
        }
        fun disabled(id: Int) = matches(text(id), true).single().config.contains(SemanticsProperties.Disabled)
        fun scrollToBottom() {
            scroll.dispatchRawDelta(scroll.maxValue.toFloat())
            settle()
        }
    }

    @Test fun managementMenuScrollsIndependentlyOfEmptyInventory() = withScreen {
        assertEquals(0, count(R.string.import_code))
        click(R.string.plugin_import_menu)
        for (id in listOf(R.string.data_packages, R.string.code_packages, R.string.no_data_packages)) {
            assertEquals(0, count(id))
        }
        for (id in listOf(R.string.import_code, R.string.import_data, R.string.plugin_page_browse,
            R.string.no_plugins, R.string.plugins_filter_environment)) assertEquals(text(id), 1, count(id))
        assertEquals(2, nodes(true).count { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null })
        assertEquals(true, matches(text(R.string.plugins_filter_all), true).single().config.getOrNull(SemanticsProperties.Selected))
        click(R.string.import_code); click(R.string.import_data); click(R.string.retry_import_cleanup)
        assertEquals(1, codeImports); assertEquals(1, dataImports); assertEquals(1, cleanup)
        click(R.string.plugins_filter_environment)
        assertEquals(1, count(R.string.plugin_env_advisory_notice))
        rule.onNodeWithText(text(R.string.plugin_env_advisory_notice)).performScrollTo().assertIsDisplayed()
    }

    @Test fun webSearchConfigurationIsNoLongerEmbeddedInAnyPluginFilter() = withScreen {
        for (tab in listOf(R.string.plugins_filter_all, R.string.plugins_filter_code, R.string.plugins_filter_data,
            R.string.plugins_filter_scripts)) {
            click(tab)
            assertEquals(0, count(R.string.web_title))
        }
    }

    @Test fun inventoryFiltersDoNotDuplicateTheEnvironmentPage() = withScreen {
        for ((tab, sections) in listOf(
            R.string.plugins_filter_code to listOf(1, 0, 0), R.string.plugins_filter_data to listOf(0, 1, 0),
            R.string.plugins_filter_scripts to listOf(0, 0, 0), R.string.plugins_filter_all to listOf(0, 0, 0))) {
            click(tab)
            val selectedTab = matches(text(tab), true).single().config
            assertEquals(Role.Tab, selectedTab.getOrNull(SemanticsProperties.Role))
            assertEquals(true, selectedTab.getOrNull(SemanticsProperties.Selected))
            assertEquals(sections, listOf(count(R.string.code_packages), count(R.string.data_packages), count(R.string.plugin_env_host_title)))
            assertEquals(0, count(R.string.plugin_env_advisory_notice))
        }
    }

    @Test fun environmentExpandsAndCollapsesWithoutLosingSummaryOrActions() = withScreen {
        assertEquals(0, count(R.string.plugins_filter_environment))
        click(R.string.plugin_import_menu)
        click(R.string.plugins_filter_environment)
        assertEquals(0, count(R.string.plugin_env_refresh))
        click(R.string.plugin_env_host_title)
        assertEquals(1, count(R.string.plugin_env_refresh))
        click(R.string.plugin_env_refresh); click(R.string.plugin_env_open_accessibility)
        assertEquals(1, refresh); assertEquals(1, accessibility)
        click(R.string.plugin_env_host_title)
        assertEquals(0, count(R.string.plugin_env_refresh))
        assertEquals(1, count(R.string.plugin_env_host_title))
    }

    @Test fun readingDisablesImportsAndKeepsCancelAndCleanup() = withScreen(staging = true) {
        assertTrue(disabled(R.string.import_code)); assertTrue(disabled(R.string.import_data))
        click(R.string.cancel_reading); click(R.string.retry_import_cleanup)
        assertEquals(1, cancel); assertEquals(1, cleanup)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun englishEnvironmentRowsPairNamesWithReadiness() = verifyEnvironment(false)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun chineseEnvironmentRowsAtLargeFont() = verifyEnvironment(true)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hyperEnglishEnvironmentRowsPairNamesWithReadiness() = verifyEnvironment(false, UiStyle.HYPER)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun hyperChineseEnvironmentRowsAtLargeFont() = verifyEnvironment(true, UiStyle.HYPER)

    private fun verifyEnvironment(dark: Boolean, style: UiStyle = UiStyle.MATERIAL3) = withScreen(
        dark = dark, style = style, fontScale = if (dark) 1.6f else 1f,
        environment = HostEnvironmentStatus(accessibilityEnabled = true, shizukuAvailable = true)) {
        click(R.string.plugin_import_menu)
        click(R.string.plugins_filter_environment)
        scroll.dispatchRawDelta(-scroll.value.toFloat())
        settle()
        for ((label, status) in listOf(
            R.string.plugin_status_accessibility to R.string.plugin_env_state_ready,
            R.string.plugin_status_shizuku to R.string.plugin_env_state_unverified,
            R.string.plugin_status_root to R.string.plugin_env_state_unavailable,
            R.string.plugin_status_lsposed to R.string.plugin_env_state_unavailable,
        )) {
            val row = matches(text(label), true).single()
            assertEquals(listOf(text(label), text(status)), row.config[SemanticsProperties.Text].map { it.text })
        }
        System.getenv("THETA_PLUGIN_UI_EVIDENCE")?.let { dir ->
            File(dir, "plugins-${style.name.lowercase()}-${if (dark) "zh-dark-large" else "en-light"}.png").outputStream().use {
                check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    @Test fun safeModeDefaultsToAllAndKeepsRecoveryActionsAcrossFilters() = withScreen(safe = true, populated = true) {
        assertEquals(1, count(R.string.safe_mode_all)); assertEquals(1, count(R.string.recovery_requested))
        rule.onNodeWithContentDescription("Disable Fixture").assertExists()
        assertEquals(1, matches(view.context.getString(R.string.suspect_plugins, "suspect.plugin")).size)
        if (count(R.string.import_data) == 0) click(R.string.plugin_import_menu)
        assertTrue(disabled(R.string.import_data))
        rule.onNodeWithContentDescription("Disable Fixture").performScrollTo().performClick(); assertEquals(1, toggles)
        click(R.string.plugin_import_menu)
        click(R.string.resume_next_start); click("Clear-data uninstall rejected.plugin")
        assertEquals(1, resume); assertEquals(1, rejected)
    }

    @Test fun invalidSavedSourceFailsClosedAndInstalledStaysTheDefaultInRecovery() = withScreen(safe = true) {
        assertEquals(true, matches(text(R.string.market_installed), true).single().config.getOrNull(SemanticsProperties.Selected))
        assertEquals(true, matches(text(R.string.plugins_filter_all), true).single().config.getOrNull(SemanticsProperties.Selected))
        view.context.getSharedPreferences("market-source", android.content.Context.MODE_PRIVATE)
            .edit().putString("url", "https://example.org/index.json").apply()
        click(R.string.market_discover)
        assertEquals(1, count(R.string.market_invalid)); assertEquals(1, count(R.string.market_configure))
        assertEquals(0, count(R.string.market_loading)); assertEquals(0, count(R.string.code_packages))
        click(R.string.market_installed)
        assertEquals(1, count(R.string.no_plugins))
    }

    @Test fun inventoryKeepsWithdrawnVersionAcrossRestartUntilUpdateActivation() {
        val plugin = ManagedPlugin(PluginManifest("sample.plugin", "Fixture", "2.0", 2, 1, "sample.Entry"),
            PluginState(enabled = false))
        val pending = PluginUpdate(from = 1, to = 2)
        plugin.updateObservation = pending
        fun inventory() = marketInventory(listOf(plugin), emptyList(), false).single()
        assertEquals(1L, inventory().previousVersion)
        plugin.updateObservation = pending.copy(startedAt = 1000)
        assertNull(inventory().previousVersion)
    }

    @Test fun normalModeHasNoRecoveryBanner() = withScreen {
        assertEquals(0, count(R.string.safe_mode_all)); assertEquals(0, count(R.string.resume_next_start))
    }

    @Test @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun largeTextAndDarkThemeKeepActionsWithinSmallScreenWidth() = withScreen(fontScale = 1.6f, dark = true) {
        click(R.string.plugin_import_menu)
        for (id in listOf(R.string.import_code, R.string.import_data, R.string.plugins_filter_environment)) {
            val node = matches(text(id), true).single()
            assertTrue("${text(id)} ${node.boundsInRoot}", node.boundsInRoot.left >= 0f && node.boundsInRoot.right <= 360f)
            // The target may begin below the fold; its layout remains full width, not ellipsized.
            assertTrue(node.size.height >= 48)
        }
    }
    @Test fun codeActionsKeepExactLabelsAndDispatchOnce() = withScreen(populated = true) {
        rule.onNodeWithContentDescription("Disable Fixture").assertExists()
        rule.onNodeWithContentDescription("Disable Fixture").performScrollTo().performClick()
        val moreLabel = view.context.getString(R.string.plugin_more_actions, "Fixture")
        rule.onNodeWithContentDescription(moreLabel).performScrollTo().performClick()
        rule.onNodeWithText("Roll back Fixture").assertIsDisplayed().performClick()
        rule.onNodeWithContentDescription(moreLabel).performScrollTo().performClick()
        rule.onNodeWithText("Uninstall Fixture").assertIsDisplayed().performClick()
        assertEquals(1, toggles); assertEquals(1, removals); assertEquals(1, rollbacks)
        assertEquals(0, count(R.string.plugin_env_advisory_notice))
    }

    @Test fun busyCodeKeepsMutationControlsDisabled() = withScreen(populated = true, busy = true) {
        rule.onNodeWithContentDescription("Disable Fixture").assertIsNotEnabled()
        val moreLabel = view.context.getString(R.string.plugin_more_actions, "Fixture")
        rule.onNodeWithContentDescription(moreLabel).assertIsNotEnabled()
    }

    @Test fun pendingDataDeletionKeepsRetryVisibleAndEnableDisabled() = withScreen(data = ManagedDataRecord(
        PluginDataRecord("sample.data", PluginDataState(version = 1, pendingDelete = true)), null)) {
        rule.onNodeWithContentDescription(view.context.getString(R.string.toggle_plugin, text(R.string.enable_data), "sample.data"))
            .assertIsNotEnabled()
        assertEquals(1, count(R.string.retry_data_uninstall))
        click(R.string.retry_data_uninstall)
        assertEquals(1, dataRemovals); assertEquals(0, dataToggles)
    }

    @Test fun miuixImportMenuRetiresActionsDuringDismissal() = importMenuRetiresActions(UiStyle.HYPER)
    @Test fun materialImportMenuRetiresActionsDuringDismissal() = importMenuRetiresActions(UiStyle.MATERIAL3)

    private fun importMenuRetiresActions(style: UiStyle) = withScreen(style = style) {
        click(R.string.plugin_import_menu)
        rule.onNodeWithText(text(R.string.import_code)).assertHasClickAction()
        val toggle = rule.onNodeWithText(text(R.string.plugin_import_menu))
        rule.mainClock.autoAdvance = false
        try {
            toggle.performClick()
            rule.mainClock.advanceTimeByFrame()
            rule.mainClock.advanceTimeByFrame()
            // The menu can still be drawn during the exit, but its actions are retired.
            rule.onNodeWithText(text(R.string.import_code)).assertDoesNotExist()
            assertEquals(0, codeImports)
        } finally {
            rule.mainClock.autoAdvance = true
        }
        click(R.string.plugin_import_menu)
        rule.onNodeWithText(text(R.string.import_code)).assertHasClickAction()
        assertEquals(2, nodes(true).count { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null })
    }

    @Test fun miuixShellKeepsImportsTabsAndEmptyStates() = shellInteractions(UiStyle.HYPER)
    @Test fun md3ShellKeepsImportsTabsAndEmptyStates() = shellInteractions(UiStyle.MATERIAL3)

    private fun shellInteractions(style: UiStyle) = withScreen(style = style) {
        assertEquals(1, count(R.string.no_plugins))
        assertEquals(0, count(R.string.no_data_packages))
        click(R.string.plugin_import_menu)
        click(R.string.import_code)
        click(R.string.import_data)
        assertEquals(1, codeImports)
        assertEquals(1, dataImports)
        click(R.string.plugins_filter_environment)
        click(R.string.plugin_env_host_title)
        click(R.string.plugin_env_refresh)
        assertEquals(1, refresh)
        rule.onNodeWithContentDescription(text(R.string.settings_back)).performClick()
        settle()
        click(R.string.market_discover)
        assertEquals(0, count(R.string.code_packages))
        click(R.string.market_installed)
        assertEquals(0, count(R.string.plugin_env_host_title))
    }

}
