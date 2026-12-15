package io.github.bytejuno.thetacore.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import io.github.bytejuno.thetacore.remote.FileRemoteControlConfigStore
import io.github.bytejuno.thetacore.remote.RemoteControlConfig
import io.github.bytejuno.thetacore.remote.RemoteControlUiState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class RemoteControlSettingsUiTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun togglesPortTokenAndCopyMcpUrlPersistCleanly() {
        val store = FileRemoteControlConfigStore(File(tempFolder.root, "remote-ui.json"))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val compose = ComposeView(activity)
            activity.setContentView(compose)

            var uiState by mutableStateOf(
                RemoteControlUiState(
                    config = RemoteControlConfig(httpEnabled = true, bindLan = true, port = 18790),
                    running = true,
                    boundPort = 18790,
                    lanIp = "192.168.10.22",
                ),
            )
            var copiedUrl: String? = null

            compose.setContent {
                MaterialTheme {
                    RemoteControlSettingsContent(
                        state = uiState,
                        copiedNotice = copiedUrl != null,
                        back = {},
                        onUpdate = { transform ->
                            val next = transform(uiState.config)
                            store.write(next)
                            uiState = uiState.copy(config = next, running = next.httpEnabled)
                        },
                        onCopyMcpUrl = { url -> copiedUrl = url },
                        historyPage = { close -> TextButton(onClick = close) { Text("Return to settings") } },
                    )
                }
            }

            composeRule.waitForIdle()
            composeRule.onNodeWithText("External control & remote link").assertIsDisplayed()
            composeRule.onNodeWithText("MCP endpoint: http://192.168.10.22:18790/mcp").assertIsDisplayed()

            // Copy /mcp URL button
            composeRule.onNodeWithText("Copy /mcp URL").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals("http://192.168.10.22:18790/mcp", copiedUrl)

            // Update port and bearer token and persist
            composeRule.onNodeWithText("18790").performScrollTo().performTextClearance()
            composeRule.onNodeWithText("Listen port (1024-65535)").performTextInput("19001")
            composeRule.onNodeWithText("Optional Bearer Token").performScrollTo().performTextInput("my-secret")
            composeRule.onNodeWithText("Tool calls").performClick()
            composeRule.onNodeWithText("Return to settings").performClick()
            composeRule.onNodeWithText("19001").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Apply HTTP & MCP settings").performScrollTo().performClick()
            composeRule.waitForIdle()

            val persisted = store.read()
            assertEquals(19001, persisted.port)
            assertEquals("my-secret", persisted.bearerToken)
            assertTrue(persisted.bindLan)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
