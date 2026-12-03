package io.github.bytejuno.thetacore.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsContrastTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun lightControlsKeepDisabledTextReadable() = verify(false)
    @Test fun darkControlsKeepDisabledTextReadable() = verify(true)

    private fun verify(dark: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            var hyper by mutableStateOf(false)
            controller.get().setContentView(ComposeView(controller.get()).apply {
                setContent {
                    val colors = if (hyper) hyperBrandScheme(dark) else thetaBrandScheme(dark)
                    MaterialTheme(colorScheme = colors) {
                        CompositionLocalProvider(
                            LocalThetaThemeTokens provides thetaTokens(colors).copy(
                                uiStyle = if (hyper) UiStyle.HYPER else UiStyle.MATERIAL3),
                            LocalSquircleEnabled provides false,
                        ) {
                            val controls: @Composable () -> Unit = {
                                Column {
                                    SettingsCard {
                                        SettingsRadioRow("Disabled choice", true, enabled = false) { error("Disabled") }
                                        SettingsRadioRow("Active choice", true) {}
                                        SettingsCardDivider()
                                        SettingsSwitchRow("Disabled switch", false, { error("Disabled") }, enabled = false)
                                    }
                                    SettingsEmptyStateCard(R.drawable.ic_settings_chevron, "Empty", "Description",
                                        "Unavailable action", actionEnabled = false, onAction = { error("Disabled") })
                                }
                            }
                            if (hyper) MiuixTheme(colors = miuixColorsFrom(colors, dark), content = controls)
                            else controls()
                        }
                    }
                }
            })
            for (style in listOf(false, true)) {
                rule.runOnIdle { hyper = style }
                val colors = if (style) hyperBrandScheme(dark) else thetaBrandScheme(dark)
                val card = if (style && !dark) colors.surfaceContainerLowest else colors.surfaceContainerLow
                for (label in listOf("Disabled choice", "Disabled switch", "Unavailable action")) {
                    rule.onNodeWithText(label).assertIsNotEnabled()
                    val layouts = mutableListOf<TextLayoutResult>()
                    rule.onNodeWithText(label, useUnmergedTree = true)
                        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
                    val foreground = layouts.single().layoutInput.style.color
                    assertEquals(colors.disabledContentColor, foreground)
                    assertTrue(themeContrast(foreground.compositeOver(card), card) >= 3.0)
                }
                rule.onNodeWithText("Active choice").assertIsEnabled().assertIsSelected()
                val selected = mutableListOf<TextLayoutResult>()
                rule.onNodeWithText("Active choice", useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(selected) }
                assertEquals(if (style) colors.primary else colors.onSurface, selected.single().layoutInput.style.color)
                System.getenv("THETA_PLUGIN_UI_EVIDENCE")?.let { dir ->
                    File(dir, "settings-${if (style) "hyper" else "material3"}-${if (dark) "dark" else "light"}.png")
                        .outputStream().use {
                            check(rule.onRoot().captureToImage().asAndroidBitmap()
                                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                        }
                }
            }
        } finally { controller.pause().stop().destroy() }
    }
}
