package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.settings.SettingsOptions
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.ChatApprovalSettings
import io.github.bytejuno.thetacore.chat.ChatDraftSnapshot
import io.github.bytejuno.thetacore.chat.ChatPersonaState
import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.chat.ChatUiActions
import io.github.bytejuno.thetacore.chat.ChatUiSnapshot
import io.github.bytejuno.thetacore.chat.DefaultChatSurface
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.settings.SettingsCodeBlock
import io.github.bytejuno.thetacore.settings.SettingsHeaderTextAction
import io.github.bytejuno.thetacore.settings.SettingsSearchBar
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import io.github.bytejuno.thetacore.chat.markdown.MarkdownTone
import io.github.bytejuno.thetacore.chat.markdown.resolveThetaMarkdownStyle
import io.github.bytejuno.thetacore.provider.ConfiguredProvider
import io.github.bytejuno.thetacore.provider.EnabledModel
import io.github.bytejuno.thetacore.provider.ModelBindings
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.provider.ProviderConnection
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
class LiquidGlassAndTypographyTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    private fun snapshot() = ChatUiSnapshot(
        ChatState(loading = false, sessionId = "glass-s"),
        ModelSelectionState(
            ProviderCatalog(
                listOf(ConfiguredProvider(ProviderConnection("p1", "Provider One", "https://example.invalid"), listOf(EnabledModel("Alpha")))),
                ModelBindings(ModelRef("p1", "Alpha")),
            ),
        ),
        ChatApprovalSettings(),
        ChatPersonaState(busy = false),
        "",
        ChatDraftSnapshot("", emptyList(), null),
        0,
    )

    private fun withHyperActivity(block: (ComponentActivity, ComposeView) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(UiStyle.HYPER) }
            val view = ComposeView(activity)
            activity.setContentView(view)
            block(activity, view)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun markdownStyleUsesMonotonicInksSemiboldHeadingsAndJetBrainsMono() {
        for (dark in listOf(false, true)) {
            val scheme = hyperBrandScheme(dark)
            val style = resolveThetaMarkdownStyle(
                tone = MarkdownTone.Answer,
                surface = scheme.surface,
                onSurface = scheme.onSurface,
                surfaceContainerLow = scheme.surfaceContainerLow,
                surfaceContainerLowest = scheme.surfaceContainerLowest,
                primary = scheme.primary,
                baseBody = TextStyle.Default,
                baseLabel = TextStyle.Default,
            )
            assertEquals(dark, style.isDark)
            val alphas = listOf(
                style.strongInk.alpha,
                style.bodyInk.alpha,
                style.quoteInk.alpha,
                style.secondaryInk.alpha,
                style.markerInk.alpha,
            )
            for ((higher, lower) in alphas.zipWithNext()) {
                assertTrue("Expected monotonic ink alpha $higher > $lower (dark=$dark)", higher > lower)
            }
            val sizes = listOf(20.sp, 18.sp, 16.5.sp, 16.sp, 15.sp, 15.sp)
            for (level in 1..6) {
                assertEquals(sizes[level - 1], style.heading(level).fontSize)
                assertEquals(FontWeight.SemiBold, style.heading(level).fontWeight)
                assertEquals(EditorialLineHeightStyle, style.heading(level).lineHeightStyle)
                assertEquals(style.strongInk, style.heading(level).color)
            }
            assertEquals(FontWeight.SemiBold, style.boldSpan().fontWeight)
            assertEquals(0.875.em, style.inlineCodeSpan().fontSize)
            assertEquals(style.tableBody.fontSize, style.tableHeader.fontSize)
            assertEquals(ThetaMonospace, style.inlineCodeSpan().fontFamily)
            assertEquals(ThetaMonospace, style.code.fontFamily)
            assertEquals(EditorialLineHeightStyle, style.body.lineHeightStyle)
            assertEquals(FontFamily.SansSerif, style.body.fontFamily)
            assertEquals(16.sp, style.body.fontSize)
            assertEquals(26.4.sp, style.body.lineHeight)
            assertEquals(0.sp, style.body.letterSpacing)
            assertEquals(13.sp, style.code.fontSize)
        }
        assertEquals(Color(0xFF141414), hyperBrandScheme(true).background)
        val light = resolveThetaMarkdownStyle(
            MarkdownTone.Answer, hyperBrandScheme(false).surface, hyperBrandScheme(false).onSurface,
            hyperBrandScheme(false).surfaceContainerLow, hyperBrandScheme(false).surfaceContainerLowest,
            hyperBrandScheme(false).primary, TextStyle.Default, TextStyle.Default,
        )
        val dark = resolveThetaMarkdownStyle(
            MarkdownTone.Answer, hyperBrandScheme(true).surface, hyperBrandScheme(true).onSurface,
            hyperBrandScheme(true).surfaceContainerLow, hyperBrandScheme(true).surfaceContainerLowest,
            hyperBrandScheme(true).primary, TextStyle.Default, TextStyle.Default,
        )
        assertFalse(light.bodyInk == dark.bodyInk)
    }

    @Test fun miuixTopBarOpensTrailAndNavigatesToTerminal() = withHyperActivity { activity, view ->
        var terminalsOpened = 0
        val callbacks = actions().copy(openTerminal = { terminalsOpened++ })
        view.setContent { ThetaTheme { DefaultChatSurface(snapshot(), callbacks) } }
        rule.onNodeWithContentDescription(activity.getString(R.string.inspector_title))
            .assertIsDisplayed()
            .performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_nav_outline)).assertIsDisplayed()
        rule.onNodeWithContentDescription(activity.getString(R.string.inspector_terminal)).assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, terminalsOpened) }
    }

    @Test fun hyperDialogsAndBottomSheetExposeDialogSemanticsAndHandleActions() = withHyperActivity { _, view ->
        var showDialog by mutableStateOf(true)
        var showConfirm by mutableStateOf(false)
        var showSheet by mutableStateOf(false)
        var confirmed = 0
        view.setContent {
            ThetaTheme {
                if (showDialog) {
                    ThetaDialog(
                        title = "Title",
                        onDismissRequest = { showDialog = false },
                        confirmLabel = "Confirm",
                        onConfirm = { confirmed++; showDialog = false; showConfirm = true },
                        dismissLabel = "Cancel",
                    ) { Text("Body") }
                }
                if (showConfirm) {
                    ThetaConfirmDialog(
                        title = "ConfirmTitle",
                        message = "ConfirmMessage",
                        confirmLabel = "Ok",
                        dismissLabel = "No",
                        onConfirm = { confirmed++; showConfirm = false; showSheet = true },
                        onDismiss = { showConfirm = false },
                    )
                }
                if (showSheet) {
                    ThetaBottomSheet(onDismissRequest = { showSheet = false }) {
                        Text("SheetBody")
                    }
                }
            }
        }
        rule.onNode(hasText("Body") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        rule.onNode(hasText("Confirm") and hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(5000) { rule.onAllNodes(hasText("ConfirmMessage") and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasText("Ok") and hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(5000) { rule.onAllNodes(hasText("SheetBody") and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
        rule.runOnIdle { assertEquals(2, confirmed) }
    }

    @Test fun statusPositiveBadgeColorsMeetWcagContrastInLightAndDark() {
        for (dark in listOf(false, true)) {
            val (bg, fg) = thetaStatusPositiveColors(dark)
            val ratio = themeContrast(fg, bg)
            assertTrue("Expected positive status contrast >= 4.5 (dark=$dark), got $ratio", ratio >= 4.5)
        }
    }

    @Test fun hyperSettingsHeaderActionSearchBarAndCodeBlockWorkCleanly() = withHyperActivity { _, view ->
        var headerClicks = 0
        var copied = 0
        var query by mutableStateOf("")
        view.setContent {
            ThetaTheme {
                androidx.compose.foundation.layout.Column {
                    SettingsHeaderTextAction(label = "Save", emphasized = true) { headerClicks++ }
                    SettingsSearchBar(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = "Search settings",
                        clearDescription = "Clear search",
                    )
                    SettingsCodeBlock(text = "http://127.0.0.1:8787/mcp", copyLabel = "Copy") { copied++ }
                }
            }
        }
        rule.onNodeWithText("Save").assertIsDisplayed().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("linux")
        rule.onNodeWithContentDescription("Clear search").assertIsDisplayed().performClick()
        rule.onNodeWithText("Copy").assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertEquals(1, headerClicks)
            assertEquals("", query)
            assertEquals(1, copied)
        }
    }

    @Test fun popupSurfaceColorsAreOpaqueWithHighContrastInLightAndDark() {
        for (dark in listOf(false, true)) {
            val scheme = hyperBrandScheme(dark)
            val popup = thetaPopupSurfaceColors(scheme, dark)
            assertEquals("Popup container must be fully opaque (dark=$dark)", 1f, popup.container.alpha, 0.001f)
            val contrast = themeContrast(scheme.onSurface, popup.container)
            assertTrue("Expected popup text contrast >= 4.5 (dark=$dark), got $contrast", contrast >= 4.5)
            if (dark) {
                assertTrue(
                    "Dark popup container must be elevated above pure black/charcoal canvas",
                    popup.container != scheme.background,
                )
            }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hyperModalSurfacesCoverContrastingPageContent() = withHyperActivity { _, view ->
        var sheet by mutableStateOf(false)
        var dark by mutableStateOf(false)
        val sample: @Composable () -> Unit = {
            Box(Modifier.size(48.dp).testTag("empty-modal-body"))
        }
        view.setContent {
            ThetaTheme(systemDark = dark) {
                Box(Modifier.fillMaxSize().background(Color.Magenta))
                if (sheet) ThetaBottomSheet(onDismissRequest = {}) { sample() }
                else ThetaDialog(onDismissRequest = {}) { sample() }
            }
        }
        for (night in listOf(false, true)) {
            for (bottomSheet in listOf(false, true)) {
                rule.runOnIdle { dark = night; sheet = bottomSheet }
                rule.mainClock.advanceTimeBy(1000)
                val sampleCenter = rule.onNodeWithTag("empty-modal-body").assertIsDisplayed()
                    .fetchSemanticsNode().boundsInRoot.center
                val pixels = rule.onRoot().captureToImage().toPixelMap()
                val center = pixels[sampleCenter.x.toInt(), sampleCenter.y.toInt()]
                assertEquals(1f, center.alpha, 0.01f)
                assertTrue("dark=$night, sheet=$bottomSheet, actual=$center",
                    if (night) center.red < 0.4f else center.green > 0.8f)
            }
        }
    }

    @Test fun hyperDropdownMenuAndSettingsOptionsRenderAndSelect() = withHyperActivity { _, view ->
        var menuOpen by mutableStateOf(true)
        var pickedMenu = ""
        var selectedOption by mutableStateOf("Low")
        view.setContent {
            ThetaTheme {
                androidx.compose.foundation.layout.Column {
                    ThetaDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        ThetaMenuItem(text = { Text("Choice A") }, onClick = { pickedMenu = "A"; menuOpen = false })
                    }
                    SettingsOptions(
                        title = "Effort",
                        choices = listOf("Low", "High"),
                        selected = selectedOption,
                        enabled = true,
                        label = { it },
                        select = { selectedOption = it },
                    )
                }
            }
        }
        rule.onNodeWithText("Choice A").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals("A", pickedMenu)
        rule.onNodeWithText("Effort").assertIsDisplayed().performClick()
        rule.onNodeWithText("High").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals("High", selectedOption)
    }
}
