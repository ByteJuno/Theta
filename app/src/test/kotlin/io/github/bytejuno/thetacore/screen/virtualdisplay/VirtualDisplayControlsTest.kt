package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsPage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VirtualDisplayControlsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun checkScreen(dark: Boolean, scale: Float, name: String) {
        val dir = Files.createTempDirectory("virtual-ui-")
        val store = VirtualDisplayPreferences(dir)
        var enabled by mutableStateOf(store.read())
        var state by mutableStateOf(VirtualDisplayState())
        var stops = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                        SettingsPage(activity.getString(R.string.device_permissions_title), {}) {
                            VirtualDisplayContent(enabled, state, true, false, false,
                                change = { store.write(it); enabled = store.read() }, stop = { stops++ })
                        }
                    }
                }
            } })
            rule.waitForIdle()
            val switch = rule.onNodeWithContentDescription(activity.getString(R.string.virtual_display_prefer))
            switch.assertIsOff().performScrollTo().performClick().assertIsOn()
            assertTrue(VirtualDisplayPreferences(dir).read())
            rule.runOnIdle { state = VirtualDisplayState(displayId = 7) }
            rule.onNodeWithText(activity.getString(R.string.virtual_display_running, 7)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.virtual_display_stop)).performScrollTo().performClick()
            assertEquals(1, stops)
            rule.onNodeWithText(activity.getString(R.string.virtual_display_title)).performScrollTo()
            System.getenv("THETA_UI_EVIDENCE")?.let { output ->
                java.io.File(output, "$name.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.runOnIdle { state = state.copy(closing = true) }
            switch.assertIsNotEnabled()
        } finally {
            controller.pause().stop().destroy()
            Files.deleteIfExists(dir.resolve("virtual-display.preference")); Files.delete(dir)
        }
    }
    @Test fun englishLightPreferenceAndStopAreAccessible() = checkScreen(false, 1f, "virtual-en-light")
    @Test @Config(qualifiers = "zh-w320dp-h800dp-mdpi")
    fun chineseDarkSmallScreenLargeFontCanReachEveryAction() = checkScreen(true, 1.6f, "virtual-zh-dark-large")
}
