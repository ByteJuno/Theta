package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.content.res.Configuration
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.execution.ModelToolNames
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ScreenPermissionReminderTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun captureFailureOffersBothShortcuts() = exercise("screen_capture", false)

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun treeFailureInPreviousLanguageShowsChineseActionsAtLargeFont() = exercise("screen_ui_tree", true)

    private fun exercise(tool: String, chinese: Boolean) {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val service = Robolectric.buildService(ThetaAccessibilityService::class.java).create()
        try {
            val activity = activityController.get()
            val oldLanguage = Configuration(activity.resources.configuration).apply {
                setLocale(if (chinese) Locale.ENGLISH else Locale.CHINESE)
            }
            val error = activity.createConfigurationContext(oldLanguage).getString(R.string.screen_permission_required)
            val binding = BindingValue.copyOf(callBinding("test", "request", "response", 0, "wire"))
            val key = "host/$tool"
            val alias = ModelToolNames.allocate(listOf(key, "host.screen/ui_tree")).getValue(key)
            val definition = FrozenDefinition(key, alias, tool, "", "{}", Risk.READ, Source.FIRST_PARTY,
                "host", "1", 1, false, "screen", false, null)
            val input = InvocationInput(binding, "chain", "session", "run", "step", 0, "{}", definition, false, Risk.READ)
            val failure = LogicalResult(Status.FAILED, Effect.NONE, error, false)
            val original = InvocationRecord(2, 1, input, definition.digest, Status.FAILED, Risk.READ, "{}", null,
                emptyList(), null, failure, emptyList(), null, false, false)
            var record by mutableStateOf(original)
            var opened = false
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
                devicePermissions = { opened = true })
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, if (chinese) 2f else 1f)) {
                    MaterialTheme(colorScheme = if (chinese) darkColorScheme() else lightColorScheme()) {
                        Surface {
                            Column { ToolCard(toolCallPart(binding, definition.modelName, "{}"), record, null, null, null, false, actions) }
                        }
                    }
                }
            }
            val accessibility = rule.onNodeWithText(activity.getString(R.string.device_accessibility_open))
            val title = if (chinese) "读取屏幕界面" else "Capture screen"
            rule.onNodeWithText(activity.getString(R.string.chat_tool_failed)).assertIsDisplayed()
            rule.onNodeWithText(title).assertExists()
            rule.onNodeWithText(definition.modelName).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.chat_tool_details)).performClick()
            rule.onNodeWithText(definition.modelName).assertExists()
            rule.onNodeWithText(activity.getString(R.string.chat_tool_hide_details)).assertDoesNotExist()
            rule.onNodeWithText(title).performClick()
            rule.onNodeWithText(definition.modelName).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.chat_collapse)).assertDoesNotExist()
            val device = rule.onNodeWithText(if (chinese) "设备权限" else "Device permissions")
            accessibility.assertIsDisplayed().performClick()
            assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(activity).nextStartedActivity.action)
            device.assertIsDisplayed().performClick()
            rule.runOnIdle {
                assertTrue(opened)
                ReflectionHelpers.callInstanceMethod<Unit>(service.get(), "onServiceConnected")
            }
            device.assertDoesNotExist()
            rule.runOnIdle { service.get().onUnbind(null) }
            device.assertIsDisplayed()
            rule.runOnIdle { record = original.copy(result = failure.copy(text = "No focused window")) }
            device.assertDoesNotExist()
            rule.runOnIdle { record = original.copy(input = input.copy(definition = definition.copy(source = Source.THIRD_PARTY))) }
            device.assertDoesNotExist()
        } finally {
            service.destroy()
            activityController.pause().stop().destroy()
        }
    }
}
