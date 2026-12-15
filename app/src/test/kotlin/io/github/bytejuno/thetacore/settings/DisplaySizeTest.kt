package io.github.bytejuno.thetacore.settings

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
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
    private fun settle() { rule.mainClock.advanceTimeBy(850); rule.waitForIdle() }
    private fun show(style: UiStyle, scale: Float, test: (ThemePreferenceStore) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val store = themePreferenceStore(activity)
            runBlocking { store.setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        state = LocalThemePreferenceState.current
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
            check(rule.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    private fun save(label: String, expected: DisplaySizes) {
        text(label).assertIsDisplayed().performClick()
        rule.waitUntil(8000) { !state.saving && state.preference.sizes == expected }
        settle()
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
