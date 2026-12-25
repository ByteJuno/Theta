package io.github.bytejuno.thetacore.automation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class AutomationEditorTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun edit(scale: Float = 1f, dark: Boolean = false) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        var saved: ScheduledTask? = null
        try {
            val activity = controller.get()
            val ref = ModelRef("local", "model")
            val choices = AutomationChoices(ProviderCatalog(listOf(ConfiguredProvider(
                ProviderConnection("local", "Local", "https://example.invalid/v1"), listOf(EnabledModel("model")))), ModelBindings(ref)), emptyList())
            val view = ComposeView(activity); activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                        AutomationEditor({ choices }, null, false, null, {}, { saved = it })
                    }
                }
            }
            rule.waitUntil(10_000) { rule.onAllNodesWithText("Local / model").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag(AutomationUiKeys.SAVE).performScrollTo().assertIsDisplayed().performClick()
            rule.onNodeWithText(activity.getString(R.string.automation_invalid)).assertExists()
            rule.onNodeWithTag(AutomationUiKeys.NAME).performScrollTo().performTextInput("Daily report")
            rule.onNodeWithTag(AutomationUiKeys.PROMPT).performScrollTo().performTextInput("Read headlines")
            rule.onNodeWithText(activity.getString(R.string.task_alarm_option)).performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.task_alarm_title)).performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag(AutomationUiKeys.SAVE).performScrollTo().assertIsDisplayed().performClick()
            rule.runOnIdle {
                assertEquals("Daily report", saved!!.name)
                assertEquals(ref, saved!!.model)
                assertEquals(ScheduleKind.DAILY, saved!!.schedule.kind)
                assertTrue(saved!!.schedule.exactWakeup)
            }
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun englishEditorValidatesThenSavesBoundModel() = edit()
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseSmallScreenLargeFontKeepsFieldsAndSaveReachable() = edit(2f, true)

    @Test fun eventModeEditorValidatesAndSavesForegroundAppTrigger() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        var saved: ScheduledTask? = null
        try {
            val activity = controller.get()
            val ref = ModelRef("local", "model")
            val choices = AutomationChoices(ProviderCatalog(listOf(ConfiguredProvider(
                ProviderConnection("local", "Local", "https://example.invalid/v1"), listOf(EnabledModel("model")))), ModelBindings(ref)), emptyList())
            val view = ComposeView(activity); activity.setContentView(view)
            view.setContent {
                MaterialTheme(colorScheme = lightColorScheme()) {
                    AutomationEditor({ choices }, null, false, null, {}, { saved = it })
                }
            }
            rule.waitUntil(10_000) { rule.onAllNodesWithText("Local / model").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag(AutomationUiKeys.NAME).performScrollTo().performTextInput("App helper")
            rule.onNodeWithTag(AutomationUiKeys.PROMPT).performScrollTo().performTextInput("Check updates")
            rule.onNodeWithText(activity.getString(R.string.task_trigger_mode_event)).performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.task_event_kind)).performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.task_event_kind_foreground_app)).performClick()
            rule.onNodeWithTag(AutomationUiKeys.SAVE).performScrollTo().assertIsNotEnabled()
            rule.onNodeWithTag(AutomationUiKeys.EVENT_PACKAGE).performScrollTo().performTextInput("com.example.app")
            rule.onNodeWithTag(AutomationUiKeys.EVENT_COOLDOWN).performScrollTo().performTextReplacement("5")
            rule.onNodeWithTag(AutomationUiKeys.EVENT_MAX_TRIGGERS).performScrollTo().performTextInput("3")
            rule.onNodeWithTag(AutomationUiKeys.SAVE).performScrollTo().assertIsEnabled().performClick()
            rule.runOnIdle {
                val trigger = requireNotNull(saved?.trigger)
                assertEquals(EventTriggerKind.FOREGROUND_APP, trigger.kind)
                assertEquals(TriggerEdge.CONNECTED, trigger.edge)
                assertEquals("com.example.app", trigger.packageFilter)
                assertEquals(5, trigger.cooldownMinutes)
                assertEquals(3, trigger.maxTriggers)
            }
        } finally { controller.pause().stop().destroy() }
    }
}
