package io.github.bytejuno.thetacore.settings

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
import io.github.bytejuno.thetacore.root.RootPermissionState
import io.github.bytejuno.thetacore.screen.AccessibilityEnhancerStore
import io.github.bytejuno.thetacore.screen.requireAccessibilityAtomicReplacement
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccessibilityEnhancementUiTest {
    @get:Rule val rule = createEmptyComposeRule()
    @get:Rule val directory = TemporaryFolder()

    @Test fun ungrantedShowsCopyAndExplicitRootWithoutAnAutomaticSwitch() = screen(false, false, 1f)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun grantedChineseDarkLargeTextPersistsOptInAndOptOut() = screen(true, true, 1.5f)

    private fun screen(granted: Boolean, dark: Boolean, fontScale: Float) {
        if (granted) requireAccessibilityAtomicReplacement()
        val store = AccessibilityEnhancerStore(directory.root)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        var grants = 0
        var restarts = 0
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    val enabled by store.enabled.collectAsState()
                    CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                        MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                            DevicePermissionsContent(DevicePermissionsStatus(false, false, false), RootPermissionState(),
                                false, {}, {}, {}, {}, accessibilityContent = {
                                    AccessibilityEnhancementContent(granted, enabled, false, false, null,
                                        "adb shell pm grant io.github.bytejuno.thetacore android.permission.WRITE_SECURE_SETTINGS",
                                        { restarts++ }, { grants++ }, store::setEnabled)
                                })
                        }
                    }
                }
            })
            rule.waitForIdle()
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            node(R.string.device_accessibility_open).performScrollTo().assertIsDisplayed()
            if (granted) {
                val toggle = rule.onNodeWithContentDescription(activity.getString(R.string.accessibility_enhancer_keep_alive))
                toggle.performScrollTo().assertIsOff().performClick()
                rule.waitForIdle()
                assertTrue(AccessibilityEnhancerStore(directory.root).load())
                toggle.assertIsOn().performClick()
                rule.waitForIdle()
                assertFalse(AccessibilityEnhancerStore(directory.root).load())
                toggle.assertIsOff()
                node(R.string.accessibility_enhancer_restart).performScrollTo().performClick()
                assertEquals(1, restarts)
                rule.onAllNodesWithText(activity.getString(R.string.accessibility_enhancer_grant_root)).assertCountEquals(0)
                node(R.string.accessibility_enhancer_keep_alive_help).performScrollTo().assertIsDisplayed()
            } else {
                rule.onAllNodesWithContentDescription(activity.getString(R.string.accessibility_enhancer_keep_alive)).assertCountEquals(0)
                node(R.string.accessibility_enhancer_grant_root).performScrollTo().performClick()
                assertEquals(1, grants)
                node(R.string.accessibility_enhancer_copy).performScrollTo().performClick()
                node(R.string.accessibility_enhancer_copied).assertIsDisplayed()
                val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
                assertTrue(clipboard.primaryClip!!.getItemAt(0).text.startsWith("adb shell pm grant "))
            }
            System.getenv("THETA_ACCESSIBILITY_UI_EVIDENCE")?.let { path ->
                val name = if (granted) "zh-dark-320dp-150-granted.png" else "en-light-ungranted.png"
                java.io.File(path, name).outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        } finally { controller.pause().stop().destroy() }
    }
}
