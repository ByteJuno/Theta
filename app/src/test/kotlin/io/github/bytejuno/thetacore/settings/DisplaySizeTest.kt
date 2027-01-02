package io.github.bytejuno.thetacore.settings

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.sdk.ui.ThetaUi
import io.github.bytejuno.thetacore.ui.theme.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DisplaySizeTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var state: ThemePreferenceState
    private var systemDark by mutableStateOf(false)
    private var sdkDark = false
    private var darkSurface = false
    private fun settle() { rule.mainClock.advanceTimeBy(850); rule.waitForIdle() }
    private fun show(style: UiStyle, scale: Float, test: (ThemePreferenceStore) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val store = themePreferenceStore(activity)
            runBlocking { store.setUiStyle(style) }
            systemDark = style == UiStyle.HYPER
            activity.setContentView(ComposeView(activity).apply { setContent {
                val configuration = Configuration(LocalConfiguration.current).apply {
                    val night = if (systemDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
                }
                CompositionLocalProvider(LocalConfiguration provides configuration, LocalDensity provides Density(1f, scale)) {
                    ThetaTheme {
                        state = LocalThemePreferenceState.current
                        sdkDark = ThetaUi.isDark
                        darkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                        AppearanceSettingsScreen {}
                    }
                }
            } })
            rule.waitUntil(8000) { ::state.isInitialized && !state.loading && state.preference.uiStyle == style }
            settle()
            test(store)
        } finally { controller.pause().stop().destroy() }
    }
    private fun text(value: String) = rule.onNodeWithText(value)
    private fun open(label: String) { text(label).performScrollTo().performClick(); settle() }
    private fun adjust(description: String) = rule.onNodeWithContentDescription(description).performScrollTo().performClick()
    private fun capture(name: String) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "sizes-$name.png").outputStream().use {
            check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    private fun save(label: String, expected: DisplaySizes) {
        text(label).assertIsDisplayed().performClick()
        rule.waitUntil(8000) { !state.saving && state.preference.sizes == expected }
        settle()
    }

    @Test @Config(qualifiers = "en-w360dp-h800dp-mdpi")
    fun switchingShellKeepsTheSettingsStackAndSearch() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            lateinit var navigator: SettingsNavigator
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme {
                    state = LocalThemePreferenceState.current
                    navigator = rememberSettingsNavigator()
                    SettingsRouteMotion(navigator.navigation) { destination ->
                        when (destination) {
                            SettingsDestination.HOME -> SettingsHome(navigator::open, navigator::back)
                            SettingsDestination.APPEARANCE -> AppearanceSettingsScreen(navigator::back)
                            else -> Unit
                        }
                    }
                }
            } })
            rule.waitUntil(8000) { ::state.isInitialized && !state.loading }
            rule.runOnIdle { navigator.open(SettingsDestination.HOME) }
            settle()
            rule.onNode(hasSetTextAction()).performTextInput("miuix")
            open("Appearance & theme")
            for (style in listOf(UiStyle.MATERIAL3, UiStyle.HYPER)) {
                val label = if (style == UiStyle.HYPER) "Miuix (Default)" else "Material 3"
                open(label)
                rule.waitUntil(8000) { !state.saving && state.preference.uiStyle == style }
                settle()
                assertEquals(SettingsDestination.APPEARANCE, navigator.navigation.current)
                text(label).assertIsSelected()
            }
            rule.runOnIdle { navigator.back() }
            settle()
            text("miuix").assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun miuixFollowsNightModeWithPendingSizeChange() = followSystem(UiStyle.HYPER)

    @Test fun materialFollowsNightModeWithPendingSizeChange() = followSystem(UiStyle.MATERIAL3)

    private fun followSystem(style: UiStyle) = show(style, 1f) { store ->
        open("显示与字号")
        adjust("增大界面大小")
        for (night in listOf(false, true, false)) {
            rule.runOnIdle { systemDark = night }
            settle()
            assertEquals(ThemeMode.SYSTEM, state.preference.mode)
            assertEquals(night, sdkDark)
            assertEquals(night, darkSurface)
            text("101%").assertIsDisplayed()
            text("保存").assertIsEnabled()
            capture("system-${style.name.lowercase()}-${if (night) "dark" else "light"}")
        }
        text("取消").performClick()
        settle()
        assertEquals(DisplaySizes(), runBlocking { store.current() }.sizes)
    }

    @Test fun previewCancelCommitAndResetStayIndependentOfPalette() = show(UiStyle.HYPER, 1f) { store ->
        open("显示与字号")
        text("保存").assertIsNotEnabled()
        adjust("增大界面大小")
        adjust("减小消息字号")
        text("101%").assertExists()
        text("99%").assertExists()
        text("取消").performClick()
        settle()
        assertEquals(DisplaySizes(), runBlocking { store.current() }.sizes)
        open("显示与字号")
        rule.onAllNodesWithText("100%").assertCountEquals(2)
        adjust("减小界面大小")
        repeat(6) { adjust("增大消息字号") }
        settle()
        capture("dark")
        save("保存", DisplaySizes(99, 106))
        assertEquals(DisplaySizes(99, 106), runBlocking { store.current() }.sizes)
        text("界面 99% · 消息 106%").assertExists()
        open("显示与字号")
        text("恢复默认").performScrollTo().performClick()
        save("保存", DisplaySizes())
        assertEquals(ThemePreference(), runBlocking { store.current() })
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun materialLargeTextKeepsControlsReachableAndClampsSlider() = show(UiStyle.MATERIAL3, 1.55f) { store ->
        open("Display and text")
        rule.onNodeWithContentDescription("Message text size").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(150f) }
        rule.onNodeWithContentDescription("Increase Message text size").assertIsNotEnabled()
        adjust("Decrease Interface size")
        text("150%").performScrollTo().assertIsDisplayed()
        capture("large")
        save("Save", DisplaySizes(99, 150))
        assertEquals(UiStyle.MATERIAL3, runBlocking { store.current() }.uiStyle)
    }

    @Test fun palettePreviewDoesNotChangeTheHostAndWallpaperKeepsTheSavedAccent() = show(UiStyle.HYPER, 1f) { store ->
        fun waitFor(palette: BuiltInPalette) {
            rule.waitUntil(8000) { !state.saving && state.preference.palette == palette }
            settle()
            assertEquals(palette, runBlocking { store.current() }.palette)
        }
        open("强调色与夜间底色")
        text("保存").assertIsNotEnabled()
        adjust("鸢尾紫")
        open("深灰")
        rule.onNodeWithContentDescription("鸢尾紫").assertIsSelected()
        capture("palette-dark")
        text("取消").performClick()
        waitFor(BuiltInPalette())
        open("强调色与夜间底色")
        adjust("青碧")
        open("深灰")
        text("保存").performClick()
        val chosen = BuiltInPalette(Accent.TEAL, NightSurface.CHARCOAL)
        waitFor(chosen)
        text("青碧 · 深灰").assertExists()
        open("使用壁纸动态配色")
        rule.waitUntil(8000) { state.preference.dynamic && !state.saving }
        open("强调色与夜间底色")
        rule.onNodeWithContentDescription("青碧").assertDoesNotExist()
        open("纯黑")
        text("保存").performClick()
        waitFor(chosen.copy(night = NightSurface.BLACK))
        open("内置配色")
        rule.waitUntil(8000) { !state.preference.dynamic && !state.saving }
        open("强调色与夜间底色")
        rule.onNodeWithContentDescription("青碧").assertIsSelected()
        open("恢复默认")
        text("保存").performClick()
        waitFor(BuiltInPalette())
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun palettePreviewKeepsSmallScreenActionsReachable() = show(UiStyle.MATERIAL3, 1.55f) { store ->
        open("Accent and night background")
        adjust("Violet")
        open("Black")
        capture("palette-large")
        text("Save").assertIsDisplayed().performClick()
        rule.waitUntil(8000) { !state.saving && state.preference.palette.night == NightSurface.BLACK }
        assertEquals(BuiltInPalette(Accent.VIOLET, NightSurface.BLACK), runBlocking { store.current() }.palette)
    }

    @Test fun generatedPalettesPreviewLocallyThenRestoreFromStorage() = show(UiStyle.HYPER, 1f) { store ->
        open("强调色与夜间底色")
        adjust("青碧")
        open("色板风格")
        capture("styles")
        open("单色")
        rule.onNodeWithContentDescription("青碧").assertDoesNotExist()
        open("色板风格")
        open("表现力")
        rule.onNodeWithContentDescription("青碧").assertIsSelected()
        text("基准色 · 青碧").assertExists()
        capture("expressive")
        assertEquals(BuiltInPalette(), runBlocking { store.current() }.palette)
        text("保存").performClick()
        val expected = BuiltInPalette(Accent.TEAL, style = PaletteStyle.EXPRESSIVE)
        rule.waitUntil(8000) { !state.saving && state.preference.palette == expected }
        assertEquals(expected, runBlocking { store.current() }.palette)
        open("强调色与夜间底色")
        open("色板风格")
        text("表现力").assertIsSelected()
        open("质感 CMF")
        text("取消").performClick()
        settle()
        assertEquals(expected, state.preference.palette)
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun lastStyleCanBeReachedWithLargeText() = show(UiStyle.MATERIAL3, 1.55f) { store ->
        open("Accent and night background")
        open("Palette style")
        text("CMF").performScrollTo().assertIsDisplayed()
        capture("styles-large")
        open("CMF")
        text("Save").assertIsDisplayed().performClick()
        rule.waitUntil(8000) { !state.saving && state.preference.palette.style == PaletteStyle.CMF }
        assertEquals(PaletteStyle.CMF, runBlocking { store.current() }.palette.style)
    }

    @Test fun swipeAndPredictivePreferencesPersistIndependently() = show(UiStyle.HYPER, 1f) { store ->
        fun expect(gestures: BackGestures) {
            rule.waitUntil(8000) { !state.saving && state.preference.gestures == gestures }
            assertEquals(gestures, runBlocking { store.current() }.gestures)
        }
        expect(BackGestures())
        text("右滑返回").assertDoesNotExist()
        open("返回手势")
        open("右滑返回")
        expect(BackGestures(false, true))
        open("预测性返回动画")
        expect(BackGestures(false, false))
        open("右滑返回")
        expect(BackGestures(true, false))
    }

    @Test fun nestedPreviewScalesOnceAndPreservesSystemFontScale() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(2f, 1.25f)) {
                    DisplayScaling(DisplaySizes(120, 110)) {
                        assertEquals(2.4f, LocalDensity.current.density, .001f)
                        assertEquals(1.25f, LocalDensity.current.fontScale, .001f)
                        DisplayScaling(DisplaySizes(90, 120)) {
                            MessageTextSize {
                                assertEquals(1.8f, LocalDensity.current.density, .001f)
                                assertEquals(1.5f, LocalDensity.current.fontScale, .001f)
                            }
                        }
                    }
                }
            } })
            settle()
        } finally { controller.pause().stop().destroy() }
    }
}
