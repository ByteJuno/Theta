package io.github.bytejuno.thetacore.subagent

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.provider.ModelRef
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
class SubagentSettingsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private var manage = false
    private lateinit var runtime: BuiltinSubagents
    private fun show(style: UiStyle = UiStyle.HYPER, scale: Float = 1f,
        initial: SubagentPreferences = SubagentPreferences(), body: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val store = SubagentPreferenceStore(activity)
            store.write(initial)
            runtime = BuiltinSubagents(store.read(), store::write) { sampleCatalog }
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        SubagentSettings(runtime, sampleCatalog, {}, { manage = true })
                    }
                }
            } })
            settle()
            body(activity)
        } finally { controller.pause().stop().destroy() }
    }
    private fun settle() { rule.mainClock.advanceTimeBy(800); rule.waitForIdle() }
    private fun saved(predicate: (SubagentPreferences) -> Boolean) {
        rule.waitUntil(5000) { predicate(runtime.preferences.value) }
        settle()
    }
    private fun capture(name: String, sheet: Boolean = false) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "subagents-" + name + ".png").outputStream().use {
            val target = if (sheet) rule.onNode(isDialog()) else rule.onRoot()
            check(target.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    private fun text(label: String) = rule.onNodeWithText(label)
    private fun choose(label: String) = rule.onNodeWithContentDescription(label).performScrollTo().performClick()

    @Test fun modelChoiceResetsIncompatibleEffortAndPersistsWithoutChangingChat() = show { activity ->
        text("高").performScrollTo().performClick()
        saved { it.reasoning == "high" }
        capture("dark")
        text("子任务模型").performClick()
        settle()
        text("跟随对话模型").assertIsDisplayed()
        text("disabled").assertDoesNotExist()
        text("image").assertDoesNotExist()
        capture("models", sheet = true)
        text("Compact").performClick()
        saved { it.model == secondary }
        assertNull(runtime.preferences.value.reasoning)
        text("高").assertDoesNotExist()
        text("中").performScrollTo().performClick()
        saved { it.reasoning == "medium" }
        choose("同时运行 · 2")
        saved { it.parallel == 2 }
        choose("每个任务的步数上限 · 16")
        saved { it.steps == 16 }
        assertEquals(SubagentPreferences(true, secondary, "medium", 2, 16), SubagentPreferenceStore(activity).read())
        assertEquals(primary, sampleCatalog.bindings.activeChatModelRef)
        text("允许分派子任务").performScrollTo().performClick()
        saved { !it.enabled }
        text("任务限制").assertDoesNotExist()
        text("恢复默认").performClick()
        saved { it == SubagentPreferences() }
        assertEquals(SubagentPreferences(), SubagentPreferenceStore(activity).read())
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun largeFontUnavailableModelCanBeRepairedAndBothGridsAreReachable() = show(UiStyle.MATERIAL3, 1.6f,
        SubagentPreferences(model = ModelRef("deleted", "Retired"))) {
        text("Retired unavailable. Choose another model.").performScrollTo().assertIsDisplayed()
        text("Subagent model").performScrollTo().performClick()
        settle()
        text("Use chat model").performClick()
        saved { it.model == null }
        choose("Concurrent tasks · 8")
        saved { it.parallel == 8 }
        choose("Step limit per task · 64")
        saved { it.steps == 64 }
        rule.onNodeWithContentDescription("Step limit per task · 64").assertIsSelected()
        capture("large")
    }
}
