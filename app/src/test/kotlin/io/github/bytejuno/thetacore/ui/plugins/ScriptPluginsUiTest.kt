package io.github.bytejuno.thetacore.ui.plugins

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ScriptPluginsUiTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun displaysScriptEntriesAndSupportsDisableAndDelete() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val compose = ComposeView(activity)
            activity.setContentView(compose)

            val entries = mutableStateListOf(
                ManagedScriptEntry(
                    id = "local/weather_fetch",
                    namespace = "local",
                    name = "weather_fetch",
                    toolKey = "script/local/weather_fetch",
                    description = "Fetch local weather",
                    path = "/data/user/0/app/files/scripts/weather_fetch.py",
                    interpreter = "python3",
                    enabled = true,
                    isZipPackage = false,
                ),
            )
            var refreshCount = 0

            compose.setContent {
                MaterialTheme {
                    Column {
                        ScriptPluginsSection(
                            entries = entries,
                            onToggle = { item ->
                                val idx = entries.indexOfFirst { it.id == item.id }
                                if (idx >= 0) entries[idx] = entries[idx].copy(enabled = !entries[idx].enabled)
                            },
                            onRefresh = { refreshCount++ },
                            onDelete = { item -> entries.removeAll { it.id == item.id } },
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNodeWithText("weather_fetch").assertIsDisplayed()
            composeRule.onNodeWithText("script/local/weather_fetch").assertDoesNotExist()
            composeRule.onNodeWithText("weather_fetch").performClick()
            composeRule.onNodeWithText("script/local/weather_fetch").assertIsDisplayed()

            // Toggle disable
            composeRule.onNodeWithContentDescription("Disable script weather_fetch").performClick()
            composeRule.waitForIdle()
            assertFalse(entries.single().enabled)
            composeRule.onNodeWithContentDescription("Enable script weather_fetch").assertIsDisplayed()

            // Refresh
            composeRule.onNodeWithText("Refresh").performClick()
            composeRule.waitForIdle()
            assertEquals(1, refreshCount)

            // Opening and dismissing the confirmation must not mutate the installed scripts.
            composeRule.onNodeWithText("Delete script").performClick()
            composeRule.waitForIdle()
            assertEquals(1, entries.size)
            composeRule.onNodeWithText(activity.getString(R.string.cancel)).performClick()
            assertEquals(1, entries.size)
            composeRule.onNodeWithText("Delete script").performClick()
            composeRule.onNode(hasText("Delete script") and hasAnyAncestor(isDialog())).performClick()
            composeRule.waitForIdle()
            assertEquals(0, entries.size)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
