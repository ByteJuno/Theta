package io.github.bytejuno.thetacore.settings

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.subagent.primary
import io.github.bytejuno.thetacore.subagent.sampleCatalog
import io.github.bytejuno.thetacore.subagent.secondary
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
class InputPredictionSettingsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var runtime: InputPredictions

    private fun show(style: UiStyle = UiStyle.HYPER, scale: Float = 1f, body: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val store = PredictionPreferenceStore(activity)
            assertEquals(PredictionPreferences(), store.read())
            runtime = InputPredictions(store.read(), store::write) { _, _, _ -> error("Unexpected model request") }
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        InputPredictionSettings(runtime, sampleCatalog, {}, {})
                    }
                }
            } })
            body(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun capture(name: String) {
        val folder = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(folder, "prediction-settings-$name.png").outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun defaultsOffAndKeepsModelAndEffortIndependentFromTheConversation() = show { activity ->
        rule.onNodeWithText(activity.getString(R.string.prediction_cost)).assertIsDisplayed()
        rule.onNodeWithText(activity.getString(R.string.prediction_model)).assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.prediction_enable)).performClick()
        rule.waitUntil(5000) { runtime.preferences.value.enabled }
        rule.chooseSetting("推理强度", "高")
        rule.waitUntil(5000) { runtime.preferences.value.effort == "high" }
        rule.onNodeWithText(activity.getString(R.string.prediction_model)).performScrollTo().performClick()
        rule.onNodeWithText("Compact").performClick()
        rule.waitUntil(5000) { runtime.preferences.value.model == secondary }
        assertEquals("high", runtime.preferences.value.effort)
        assertNull(runtime.preferences.value.route(sampleCatalog)?.reasoning)
        assertEquals(primary, sampleCatalog.bindings.activeChatModelRef)
        assertEquals(runtime.preferences.value, PredictionPreferenceStore(activity).read())
        capture("miuix-dark")
        rule.onNodeWithText(activity.getString(R.string.prediction_enable)).performScrollTo().performClick()
        rule.waitUntil(5000) { !runtime.preferences.value.enabled }
        rule.onNodeWithText(activity.getString(R.string.prediction_model)).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun narrowMaterialPageKeepsTheCostNoticeAndFinalHelpReachable() = show(UiStyle.MATERIAL3, 1.5f) { activity ->
        rule.onNodeWithText(activity.getString(R.string.prediction_enable)).performClick()
        rule.waitUntil(5000) { runtime.preferences.value.enabled }
        rule.onNodeWithText(activity.getString(R.string.prediction_cost)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(activity.getString(R.string.prediction_help)).performScrollTo().assertIsDisplayed()
        capture("material-large")
    }

    @Test fun damagedPreferencesDisablePredictionInsteadOfGuessingAProvider() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val preferences = activity.getSharedPreferences("input_predictions", Context.MODE_PRIVATE)
            assertTrue(preferences.edit().putBoolean("enabled", true).putString("provider", "missing-model").commit())
            assertEquals(PredictionPreferences(), PredictionPreferenceStore(activity).read())
        } finally { controller.pause().stop().destroy() }
    }
}
