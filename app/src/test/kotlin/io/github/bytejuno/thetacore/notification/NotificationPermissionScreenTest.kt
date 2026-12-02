package io.github.bytejuno.thetacore.notification

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.root.RootPermissionState
import io.github.bytejuno.thetacore.settings.DevicePermissionsContent
import io.github.bytejuno.thetacore.settings.DevicePermissionsStatus
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.*
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class NotificationPermissionScreenTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun retryDisableWritesFalseAndStaysUnreadableAfterReopeningStore() {
        val directory = Files.createTempDirectory("notification-disable").toFile()
        val writer = SupervisorJob()
        val reader = SupervisorJob()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val env = ToolEnv("run", "session", "call", true, { _, _ -> })
        fun assertUnavailable(history: NotificationHistory) {
            val tool = RecentNotificationsTool(history, activity::getString)
            val result = runBlocking { tool.call(buildJsonObject {}, env) }
            assertTrue(result.isError)
            assertEquals(activity.getString(R.string.notification_unavailable), result.text)
        }
        try {
            val store = NotificationPreference(directory, CoroutineScope(Dispatchers.IO + writer))
            store.write(true)
            val writes = mutableListOf<Boolean>()
            lateinit var history: NotificationHistory
            history = NotificationHistory({ true }, store.read()) { enabled ->
                writes += enabled
                assertUnavailable(history)
                if (writes.size == 1) throw IOException("First disable write failed")
                store.write(enabled)
            }
            history.record("key") { RecentNotification("pkg", "App", "Title", "Text", 1, null) }
            assertEquals(1, history.refresh().count)
            activity.setContentView(ComposeView(activity).apply { setContent {
                val state by history.state.collectAsState()
                var feedback by remember { mutableStateOf<Int?>(null) }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    NotificationPermissionContent(state, false, feedback, {}, { enabled ->
                        try { history.setEnabled(enabled) }
                        catch (_: IOException) { feedback = R.string.notification_save_failed }
                    }, history::clearHistory)
                }
            } })
            rule.onNodeWithText(activity.getString(R.string.notification_history_toggle)).performScrollTo().performClick()
            rule.runOnIdle {
                assertEquals(listOf(false), writes)
                assertTrue(store.read())
                assertEquals(0, history.refresh().count)
                history.record("later") { error("Must not inspect notifications during retry") }
                assertUnavailable(history)
            }
            val retry = rule.onNodeWithText(activity.getString(R.string.notification_retry_disable))
            retry.performScrollTo().performClick()
            retry.assertDoesNotExist()
            rule.runOnIdle {
                assertEquals(listOf(false, false), writes)
                assertUnavailable(history)
            }
            runBlocking { writer.cancelAndJoin() }
            val reopened = NotificationPreference(directory, CoroutineScope(Dispatchers.IO + reader))
            assertUnavailable(NotificationHistory({ true }, reopened.read()))
        } finally {
            controller.pause().stop().destroy()
            runBlocking { writer.cancelAndJoin(); reader.cancelAndJoin() }
            directory.deleteRecursively()
        }
    }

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
                                    setEnabled = { toggles++; state = state.copy(enabled = it, disablePending = false) },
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
            rule.runOnIdle { state = state.copy(disablePending = true); feedback = null }
            toggle.performScrollTo().assertIsOff().assertIsNotEnabled()
            rule.onNodeWithText(activity.getString(R.string.notification_disable_pending)).performScrollTo().assertIsDisplayed()
            val retry = rule.onNodeWithText(activity.getString(R.string.notification_retry_disable))
            val revoke = rule.onNodeWithText(activity.getString(R.string.notification_revoke_access))
            revoke.performScrollTo().assertIsDisplayed()
            System.getenv("THETA_NOTIFICATION_UI_EVIDENCE")?.let { dir ->
                val name = if (dark) "zh-dark-disable.png" else "en-light-disable.png"
                java.io.File(dir, name).outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            revoke.performClick()
            assertEquals(2, opens)
            retry.performScrollTo().performClick()
            toggle.performScrollTo().assertIsEnabled().assertIsOff()
            retry.assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun englishSmallScreenLargeFontStateAndActions() = exercise(false)
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun chineseSmallScreenLargeFontDarkStateAndActions() = exercise(true)
}
