package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import io.github.bytejuno.thetacore.HostPluginPageContainer
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.ui.LocalThetaPageBack
import io.github.bytejuno.thetacore.sdk.ui.ThetaCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaConfirmDialog
import io.github.bytejuno.thetacore.sdk.ui.ThetaDialog
import io.github.bytejuno.thetacore.sdk.ui.ThetaDivider
import io.github.bytejuno.thetacore.sdk.ui.ThetaEmptyStateCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaFilterChip
import io.github.bytejuno.thetacore.sdk.ui.ThetaHintText
import io.github.bytejuno.thetacore.sdk.ui.ThetaLinkRow
import io.github.bytejuno.thetacore.sdk.ui.ThetaPrimaryButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaRadioRow
import io.github.bytejuno.thetacore.sdk.ui.ThetaSectionTitle
import io.github.bytejuno.thetacore.sdk.ui.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.sdk.ui.ThetaSettingsPage
import io.github.bytejuno.thetacore.sdk.ui.ThetaStatusBadge
import io.github.bytejuno.thetacore.sdk.ui.ThetaSwitchRow
import io.github.bytejuno.thetacore.sdk.ui.ThetaText
import io.github.bytejuno.thetacore.sdk.ui.ThetaTextField
import io.github.bytejuno.thetacore.sdk.ui.ThetaUi
import io.github.bytejuno.thetacore.sdk.ui.ThetaUiStyle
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
@Config(application = Application::class, sdk = [33], qualifiers = "en-w400dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class HostThetaUiKitTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun withActivity(style: UiStyle?, block: (ComponentActivity, ComposeView) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            if (style != null) {
                runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            }
            val view = ComposeView(activity)
            activity.setContentView(view)
            block(activity, view)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun verifyHostStyle(style: UiStyle, expectedSdkStyle: ThetaUiStyle, dark: Boolean) =
        withActivity(style) { activity, view ->
            var connected = false
            var observedStyle: ThetaUiStyle? = null
            var observedHyper = false
            var observedDark = false
            var backClicks = 0
            var switched by mutableStateOf(false)
            var radioSelected by mutableIntStateOf(0)
            var linkClicks = 0
            var primaryClicks = 0
            var chipSelected by mutableStateOf(false)
            var tabSelected by mutableIntStateOf(0)
            var inputText by mutableStateOf("")
            var showDialog by mutableStateOf(false)
            var showConfirm by mutableStateOf(false)
            var dialogConfirmed = 0
            var confirmAccepted = 0
            var emptyActionClicks = 0

            view.setContent {
                ThetaTheme(systemDark = dark) {
                    CompositionLocalProvider(
                        LocalThetaPageBack provides { backClicks++ },
                        LocalHostSystemBarsConsumed provides true,
                    ) {
                        connected = ThetaUi.isHostConnected
                        observedStyle = ThetaUi.style
                        observedHyper = ThetaUi.isHyper
                        observedDark = ThetaUi.isDark
                        ThetaSettingsPage(title = "Plugin Demo") {
                            ThetaSectionTitle("Controls")
                            ThetaCard {
                                ThetaSwitchRow(
                                    title = "Enable sync",
                                    checked = switched,
                                    onCheckedChange = { switched = it },
                                    modifier = Modifier.testTag("switch-row"),
                                    subtitle = "Sync state",
                                )
                                ThetaDivider()
                                ThetaRadioRow(
                                    label = "Option A",
                                    selected = radioSelected == 0,
                                    onClick = { radioSelected = 0 },
                                )
                                ThetaRadioRow(
                                    label = "Option B",
                                    selected = radioSelected == 1,
                                    onClick = { radioSelected = 1 },
                                )
                                ThetaLinkRow(
                                    title = "Details",
                                    summary = "Open details",
                                    onClick = { linkClicks++ },
                                )
                            }
                            ThetaHintText("Helper description")
                            ThetaStatusBadge(label = "Ready", positive = true)
                            ThetaFilterChip(
                                selected = chipSelected,
                                onClick = { chipSelected = !chipSelected },
                                label = "Filter",
                            )
                            ThetaSegmentedTabs(
                                labels = listOf("One", "Two"),
                                selectedIndex = tabSelected,
                                onSelect = { tabSelected = it },
                            )
                            ThetaTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                placeholder = { ThetaText("Type here") },
                            )
                            ThetaPrimaryButton(onClick = { primaryClicks++; showDialog = true }) {
                                ThetaText("Open Dialog")
                            }
                            ThetaEmptyStateCard(
                                title = "Empty title",
                                message = "Empty message",
                                actionLabel = "Open Confirm",
                                onAction = { emptyActionClicks++; showConfirm = true },
                            )
                        }
                        if (showDialog) {
                            ThetaDialog(
                                title = "Custom Dialog",
                                onDismissRequest = { showDialog = false },
                                confirmLabel = "Apply",
                                onConfirm = { dialogConfirmed++; showDialog = false },
                                dismissLabel = "Close",
                                onDismiss = { showDialog = false },
                            ) {
                                ThetaText("Dialog body")
                            }
                        }
                        if (showConfirm) {
                            ThetaConfirmDialog(
                                title = "Confirm Action",
                                message = "Proceed now?",
                                confirmLabel = "Yes",
                                dismissLabel = "No",
                                onConfirm = { confirmAccepted++; showConfirm = false },
                                onDismiss = { showConfirm = false },
                            )
                        }
                    }
                }
            }
            rule.waitForIdle()
            assertTrue(connected)
            assertEquals(expectedSdkStyle, observedStyle)
            assertEquals(expectedSdkStyle == ThetaUiStyle.HYPER, observedHyper)
            assertEquals(dark, observedDark)

            rule.onNodeWithContentDescription(activity.getString(R.string.settings_back)).performClick()
            assertEquals(1, backClicks)

            rule.onNodeWithTag("switch-row").performScrollTo().performClick()
            assertTrue(switched)

            rule.onNodeWithText("Option B").performScrollTo().performClick()
            assertEquals(1, radioSelected)

            rule.onNodeWithText("Details").performScrollTo().performClick()
            assertEquals(1, linkClicks)

            rule.onNodeWithText("Ready").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Filter").performScrollTo().performClick()
            assertTrue(chipSelected)

            rule.onNodeWithText("Two").performScrollTo().performClick()
            assertEquals(1, tabSelected)

            rule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("hello")
            assertEquals("hello", inputText)

            rule.onNodeWithText("Open Dialog").performScrollTo().performClick()
            rule.waitUntil(5000) { rule.onAllNodesWithText("Custom Dialog").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Apply").performClick()
            assertEquals(1, primaryClicks)
            assertEquals(1, dialogConfirmed)

            rule.onNodeWithText("Open Confirm").performScrollTo().performClick()
            rule.waitUntil(5000) { rule.onAllNodesWithText("Confirm Action").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Yes").performClick()
            assertEquals(1, emptyActionClicks)
            assertEquals(1, confirmAccepted)
        }

    @Test
    fun hostHyperLightProvidesMiuixKitAndWiresInteractions() =
        verifyHostStyle(UiStyle.HYPER, ThetaUiStyle.HYPER, dark = false)

    @Test
    fun hostHyperDarkProvidesMiuixKitAndWiresInteractions() =
        verifyHostStyle(UiStyle.HYPER, ThetaUiStyle.HYPER, dark = true)

    @Test
    fun hostMaterial3ProvidesMd3KitAndWiresInteractions() =
        verifyHostStyle(UiStyle.MATERIAL3, ThetaUiStyle.MATERIAL3, dark = false)

    @Test
    fun standaloneFallbackWorksWithoutHostTheme() = withActivity(style = null) { _, view ->
        var connected = true
        var switched by mutableStateOf(false)
        var text by mutableStateOf("")
        var clicked = 0

        view.setContent {
            connected = ThetaUi.isHostConnected
            Column {
                ThetaSettingsPage(title = "Standalone") {
                    ThetaCard {
                        ThetaSwitchRow(
                            title = "Fallback switch",
                            checked = switched,
                            onCheckedChange = { switched = it },
                        )
                    }
                    ThetaTextField(value = text, onValueChange = { text = it })
                    ThetaPrimaryButton(onClick = { clicked++ }) { ThetaText("Run") }
                }
            }
        }
        rule.waitForIdle()
        assertFalse(connected)

        rule.onNodeWithText("Fallback switch").performClick()
        assertTrue(switched)

        rule.onNode(hasSetTextAction()).performTextReplacement("abc")
        assertEquals("abc", text)

        rule.onNodeWithText("Run").performClick()
        assertEquals(1, clicked)
    }

    @Test
    fun pluginHostContainerSupportsNativeSwipeBackForNestedAndCustomPages() = withActivity(UiStyle.HYPER) { activity, view ->
        var subPage by mutableStateOf(false)
        var customMode by mutableStateOf(false)
        var leftPlugin = 0

        view.setContent {
            ThetaTheme(systemDark = false) {
                HostPluginPageContainer(onBack = { leftPlugin++ }) {
                    if (customMode) {
                        Box(Modifier.fillMaxSize().testTag("custom-plugin-surface")) {
                            ThetaText("Custom Surface")
                        }
                    } else if (subPage) {
                        ThetaSettingsPage(title = "Sub Detail", onBack = { subPage = false }) {
                            ThetaCard(Modifier.testTag("sub-surface")) {
                                ThetaText("Sub Body")
                            }
                        }
                    } else {
                        ThetaSettingsPage(title = "Plugin Root") {
                            ThetaCard(Modifier.testTag("root-surface")) {
                                ThetaLinkRow(title = "Open Sub", onClick = { subPage = true })
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()

        // Navigate into nested plugin sub-page, then swipe right -> pops sub-page only.
        rule.onNodeWithText("Open Sub").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Sub Body").assertIsDisplayed()
        rule.onNodeWithTag("sub-surface").performTouchInput { swipeRight() }
        rule.mainClock.advanceTimeBy(480)
        rule.waitForIdle()
        assertFalse(subPage)
        assertEquals(0, leftPlugin)

        // Swiping right on plugin root invokes host leavePage callback.
        rule.onNodeWithTag("root-surface").performTouchInput { swipeRight() }
        rule.mainClock.advanceTimeBy(480)
        rule.waitForIdle()
        assertEquals(1, leftPlugin)

        // Custom Compose plugin page without ThetaSettingsPage still gets outer swipe-back.
        rule.runOnIdle { customMode = true }
        rule.waitForIdle()
        rule.onNodeWithTag("custom-plugin-surface").performTouchInput { swipeRight() }
        rule.mainClock.advanceTimeBy(480)
        rule.waitForIdle()
        assertEquals(2, leftPlugin)

        // System back dispatcher also routes cleanly.
        rule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(3, leftPlugin)
    }
}
