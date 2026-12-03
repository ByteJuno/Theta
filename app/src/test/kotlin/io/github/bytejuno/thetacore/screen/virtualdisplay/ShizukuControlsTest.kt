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
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.root.RootPermissionState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShizukuControlsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun checkScreen(dark: Boolean, scale: Float, name: String) {
        var state by mutableStateOf(ShizukuStatus())
        var channel by mutableStateOf(VirtualDisplayChannel.AUTO)
        var requests = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                        DevicePermissionsContent(DevicePermissionsStatus(false, false, false), RootPermissionState(), false,
                            {}, {}, {}, {}, virtualDisplayContent = {
                                ShizukuControls(state, channel, false, { requests++ }, { channel = it })
                            })
                    }
                }
            } })
            rule.onNodeWithText(activity.getString(R.string.virtual_shizuku_missing)).performScrollTo().assertIsDisplayed()
            val connect = rule.onNodeWithText(activity.getString(R.string.virtual_shizuku_connect))
            connect.assertIsNotEnabled(); assertEquals(0, requests)
            rule.runOnIdle { state = ShizukuStatus(installed = true, running = true) }
            rule.onNodeWithText(activity.getString(R.string.virtual_shizuku_unauthorized)).assertExists()
            connect.performScrollTo().performClick(); assertEquals(1, requests)
            rule.runOnIdle { state = state.copy(ready = true) }
            connect.assertIsNotEnabled()
            rule.onNodeWithText(activity.getString(R.string.virtual_shizuku_ready)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.virtual_channel_shizuku)).performScrollTo().performClick()
            rule.runOnIdle { assertEquals(VirtualDisplayChannel.SHIZUKU, channel) }
            rule.onNodeWithText(activity.getString(R.string.virtual_channel_root)).performScrollTo().performClick()
            rule.runOnIdle { assertEquals(VirtualDisplayChannel.ROOT, channel) }
            rule.onNodeWithText(activity.getString(R.string.virtual_channel_auto)).performScrollTo().performClick()
            rule.runOnIdle { assertEquals(VirtualDisplayChannel.AUTO, channel) }
            System.getenv("THETA_UI_EVIDENCE")?.let { output ->
                java.io.File(output, "$name.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun englishPermissionStatesAndChannelActions() = checkScreen(false, 1f, "shizuku-en-light")
    @Test @Config(qualifiers = "zh-w320dp-h800dp-mdpi")
    fun chineseLargeFontPermissionStatesAndChannelActions() = checkScreen(true, 1.6f, "shizuku-zh-dark-large")
}
