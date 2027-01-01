package io.github.bytejuno.thetacore.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.CharacterLibraryActions
import io.github.bytejuno.thetacore.chat.ChatPersonaState
import io.github.bytejuno.thetacore.chat.rememberCharacterLibraryState
import io.github.bytejuno.thetacore.plugin.HostEnvironmentStatus
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.PluginRestorePolicy
import io.github.bytejuno.thetacore.ui.plugins.MarketDiscoverContent
import io.github.bytejuno.thetacore.ui.plugins.PluginsScreen
import io.github.bytejuno.thetacore.ui.theme.DisplaySizes
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w1200dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class TabletSettingsLayoutTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun withStyle(
        style: UiStyle,
        content: @Composable (ComponentActivity) -> Unit,
        check: (ComponentActivity) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent { ThetaTheme { content(activity) } }
            rule.waitForIdle()
            check(activity)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun policyHelpersMatchBreakpointsAndPadding() {
        assertFalse(isCompactSettingsTopBar(availableWidthPx = 360f, availableHeightPx = 800f, unscaledDensity = 1f))
        assertTrue(isCompactSettingsTopBar(availableWidthPx = 800f, availableHeightPx = 360f, unscaledDensity = 1f))
        assertTrue(isCompactSettingsTopBar(availableWidthPx = 1024f, availableHeightPx = 640f, unscaledDensity = 1f))
        assertTrue(isCompactSettingsTopBar(availableWidthPx = 600f, availableHeightPx = 800f, unscaledDensity = 1f))
        assertFalse(isCompactSettingsTopBar(availableWidthPx = 599f, availableHeightPx = 480f, unscaledDensity = 1f))
        // Unscaled density 2f on a 1080px phone stays portrait phone (<600dp) regardless of UI scaling.
        assertFalse(isCompactSettingsTopBar(availableWidthPx = 1080f, availableHeightPx = 2400f, unscaledDensity = 2f))

        assertEquals(0.dp, settingsHorizontalCenterPadding(360.dp))
        assertEquals(0.dp, settingsHorizontalCenterPadding(800.dp))
        assertEquals(180.dp, settingsHorizontalCenterPadding(1200.dp))
    }

    @Test fun hyperSettingsHomeCentersContentWithFullWidthScroll() = verifySettingsHome(UiStyle.HYPER)
    @Test fun materialSettingsHomeCentersContentWithFullWidthScroll() = verifySettingsHome(UiStyle.MATERIAL3)

    private fun verifySettingsHome(style: UiStyle) = withStyle(
        style = style,
        content = { SettingsHome(navigate = {}, back = {}) },
    ) {
        val searchBounds = rule.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("Expected left gutter >= 180dp, got ${searchBounds.left}", searchBounds.left >= 180f)
        assertTrue("Expected right gutter >= 180dp, got ${1200f - searchBounds.right}", (1200f - searchBounds.right) >= 180f)
        assertTrue("Expected centered width <= 840dp, got ${searchBounds.width}", searchBounds.width <= 840f)

        val scrollMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val scrollBounds = rule.onNode(scrollMatcher).fetchSemanticsNode().boundsInRoot
        assertTrue("Expected full-width scroll viewport >= 1100dp, got ${scrollBounds.width}", scrollBounds.width >= 1100f)
    }

    private fun measureHyperTopBarHeight(): Float {
        var topHeight = 0f
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(UiStyle.HYPER) }
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                ThetaTheme {
                    MiuixSettingsShell(
                        title = "Settings",
                        onBack = {},
                        applySystemBarInsets = false,
                        contentUnderTopBar = true,
                    ) {
                        val top = LocalSettingsTopBarPadding.current.calculateTopPadding()
                        Box(Modifier.fillMaxSize().padding(top = top).testTag("body_start")) {
                            Text("Body")
                        }
                    }
                }
            }
            rule.waitForIdle()
            topHeight = rule.onNodeWithTag("body_start").fetchSemanticsNode().boundsInRoot.top
        } finally {
            controller.pause().stop().destroy()
        }
        return topHeight
    }

    @Test fun miuixTopBarCompactsOnWideWindow() {
        val wideHeight = measureHyperTopBarHeight()
        assertTrue("Expected compact top bar on 1200x760dp (< 85dp), got $wideHeight", wideHeight in 40f..85f)
    }

    @Test @Config(qualifiers = "en-w800dp-h360dp-mdpi")
    fun miuixTopBarCompactsOnPhoneLandscape() {
        val landscapeHeight = measureHyperTopBarHeight()
        assertTrue("Expected compact top bar on 800x360dp (< 85dp), got $landscapeHeight", landscapeHeight in 40f..85f)
    }

    @Test @Config(qualifiers = "en-w550dp-h760dp-mdpi")
    fun miuixTopBarExpandsOnPortraitPhoneEvenWithInAppScaling() {
        var topHeight = 0f
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking {
                themePreferenceStore(activity).apply {
                    setUiStyle(UiStyle.HYPER)
                    setSizes(DisplaySizes(interfacePercent = 90, messagePercent = 100))
                }
            }
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                ThetaTheme {
                    MiuixSettingsShell(
                        title = "Settings",
                        onBack = {},
                        applySystemBarInsets = false,
                        contentUnderTopBar = true,
                    ) {
                        val top = LocalSettingsTopBarPadding.current.calculateTopPadding()
                        Box(Modifier.fillMaxSize().padding(top = top).testTag("body_start")) {
                            Text("Body")
                        }
                    }
                }
            }
            rule.waitForIdle()
            topHeight = rule.onNodeWithTag("body_start").fetchSemanticsNode().boundsInRoot.top
        } finally {
            controller.pause().stop().destroy()
        }
        assertTrue("Expected expanded large-title bar on 550dp phone at 90% UI scale (> 78px), got $topHeight", topHeight > 78f)
    }

    @Test fun hyperIdentitiesCentersTabsOnTablet() = verifyIdentities(UiStyle.HYPER)
    @Test fun materialIdentitiesCentersTabsOnTablet() = verifyIdentities(UiStyle.MATERIAL3)

    private fun verifyIdentities(style: UiStyle) = withStyle(
        style = style,
        content = {
            val actions = CharacterLibraryActions(
                list = { emptyList() },
                portrait = { null },
                save = { _, _, _, _ -> null },
                delete = { false },
                start = { _, _, _, _ -> },
            )
            val charState = rememberCharacterLibraryState(actions)
            IdentitiesContent(
                personas = false,
                onSelectTab = {},
                characterState = charState,
                characterActions = actions,
                personaState = ChatPersonaState(busy = false),
                personaEnabled = true,
                onReloadPersonas = {},
                onSelectPersona = {},
                back = {},
                onPlugins = {},
                onCharacterStarted = {},
            )
        },
    ) { activity ->
        val leftTab = rule.onNodeWithText(activity.getString(R.string.identity_characters)).fetchSemanticsNode().boundsInRoot
        val rightTab = rule.onNodeWithText(activity.getString(R.string.identity_personas)).fetchSemanticsNode().boundsInRoot
        assertTrue("Expected left tab inset >= 180dp, got ${leftTab.left}", leftTab.left >= 180f)
        assertTrue("Expected right tab inset >= 180dp, got ${1200f - rightTab.right}", (1200f - rightTab.right) >= 180f)
        assertTrue("Expected tab strip width <= 840dp, got ${rightTab.right - leftTab.left}", (rightTab.right - leftTab.left) <= 840f)
    }

    @Test fun hyperPluginsAndMarketCenterOnTablet() = verifyPluginsAndMarket(UiStyle.HYPER)
    @Test fun materialPluginsAndMarketCenterOnTablet() = verifyPluginsAndMarket(UiStyle.MATERIAL3)

    private fun verifyPluginsAndMarket(style: UiStyle) = withStyle(
        style = style,
        content = { activity ->
            val manager = PluginManager(activity)
            PluginsScreen(
                manager = manager,
                onMarketStage = { _, _ -> },
                plugins = emptyList(),
                dataInventory = emptyList(),
                failures = emptyList(),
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
            )
        },
    ) { activity ->
        val installedTab = rule.onNodeWithText(activity.getString(R.string.market_installed)).fetchSemanticsNode().boundsInRoot
        val discoverTab = rule.onNodeWithText(activity.getString(R.string.market_discover)).fetchSemanticsNode().boundsInRoot
        assertTrue("Expected installed tab inset >= 180dp, got ${installedTab.left}", installedTab.left >= 180f)
        assertTrue("Expected discover tab inset >= 180dp, got ${1200f - discoverTab.right}", (1200f - discoverTab.right) >= 180f)

        val filterChip = rule.onNodeWithText(activity.getString(R.string.plugins_filter_all)).fetchSemanticsNode().boundsInRoot
        assertTrue("Expected installed content inset >= 180dp, got ${filterChip.left}", filterChip.left >= 180f)

        rule.onNodeWithText(activity.getString(R.string.market_discover)).performClick()
        rule.mainClock.advanceTimeBy(300)
        rule.waitForIdle()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithContentDescription(activity.getString(R.string.market_configure)).fetchSemanticsNodes().isNotEmpty()
        }
        val configureBounds = rule.onNodeWithContentDescription(activity.getString(R.string.market_configure)).fetchSemanticsNode().boundsInRoot
        assertTrue("Expected discover content inset >= 180dp, got ${configureBounds.left}", configureBounds.left >= 180f)
        assertTrue("Expected discover content right inset >= 180dp, got ${1200f - configureBounds.right}", (1200f - configureBounds.right) >= 180f)
    }

    @Test fun marketDiscoverContentCenteredInShell() = withStyle(
        style = UiStyle.HYPER,
        content = {
            MiuixSettingsShell(title = "Market", onBack = {}, applySystemBarInsets = false, contentUnderTopBar = true) {
                MarketDiscoverContent(
                    source = null,
                    isCustomSource = false,
                    index = null,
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
                )
            }
        },
    ) { activity ->
        val buttonBounds = rule.onNodeWithText(activity.getString(R.string.market_configure)).getUnclippedBoundsInRoot()
        assertTrue("Expected left gutter >= 180dp, got ${buttonBounds.left}", buttonBounds.left >= 180.dp)
        assertTrue("Expected right gutter >= 180dp, got ${1200.dp - buttonBounds.right}", (1200.dp - buttonBounds.right) >= 180.dp)
    }
}
