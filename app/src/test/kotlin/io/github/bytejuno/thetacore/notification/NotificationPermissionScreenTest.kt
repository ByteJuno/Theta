package io.github.bytejuno.thetacore.notification

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.root.RootPermissionState
import io.github.bytejuno.thetacore.settings.DevicePermissionsContent
import io.github.bytejuno.thetacore.settings.DevicePermissionsStatus
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class NotificationPermissionScreenTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun exercise(dark: Boolean) {
        var state by mutableStateOf(NotificationAccessState())
        var feedback by mutableStateOf<Int?>(null)
        var busy by mutableStateOf(false)
        var opens = 0; var toggles = 0; var clears = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                        DevicePermissionsContent(DevicePermissionsStatus(false, false, false), RootPermissionState(), false,
                            {}, {}, {}, {}, notificationContent = {
                                NotificationPermissionContent(state, busy, feedback,
                                    openSettings = { opens++; feedback = R.string.device_settings_failed },
                                    setEnabled = { toggles++; state = state.copy(enabled = it) },
                                    clear = { clears++; state = state.copy(count = 0); feedback = R.string.notification_cleared })
                            })
                    }
                }
            } })
            rule.waitForIdle()
            assertEquals(0, opens); assertEquals(0, toggles)
            rule.onAllNodesWithText(activity.getString(R.string.notification_access_off)).onLast().assertExists()
            rule.onNodeWithText(activity.getString(R.string.notification_clear)).performScrollTo().assertIsNotEnabled()
            val toggle = rule.onNodeWithText(activity.getString(R.string.notification_history_toggle))
            toggle.performScrollTo().assertIsOff()
            val bounds = toggle.fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.left >= 0 && bounds.right <= 360 && bounds.height >= 48)
            toggle.performClick().assertIsOn()
            rule.onNodeWithText(activity.getString(R.string.notification_reading_disabled)).assertExists()
            val settings = rule.onNodeWithText(activity.getString(R.string.notification_open_settings)).performScrollTo()
            val buttonBounds = settings.fetchSemanticsNode().boundsInRoot
            assertTrue(buttonBounds.left >= 0 && buttonBounds.right <= 360 && buttonBounds.height >= 48)
            settings.performClick()
            rule.onNodeWithText(activity.getString(R.string.device_settings_failed)).performScrollTo().assertIsDisplayed()
            rule.runOnIdle { state = state.copy(granted = true, count = 2); feedback = null }
            rule.onAllNodesWithText(activity.getString(R.string.notification_access_ready)).onLast().assertExists()
            rule.onNodeWithText(activity.getString(R.string.notification_reading_enabled)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.notification_clear)).performScrollTo().performClick().assertIsNotEnabled()
            rule.onNodeWithText(activity.getString(R.string.notification_cleared)).performScrollTo().assertIsDisplayed()
            rule.runOnIdle { busy = true }
            toggle.performScrollTo().assertIsNotEnabled()
            rule.runOnIdle { busy = false }
            toggle.performClick().assertIsOff()
            assertEquals(1, opens); assertEquals(2, toggles); assertEquals(1, clears)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun englishSmallScreenLargeFontStateAndActions() = exercise(false)
    @Test @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun chineseSmallScreenLargeFontDarkStateAndActions() = exercise(true)
}
