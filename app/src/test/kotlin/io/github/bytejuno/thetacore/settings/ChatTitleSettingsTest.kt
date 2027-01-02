package io.github.bytejuno.thetacore.settings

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
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.modalCaptureTarget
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
class ChatTitleSettingsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var runtime: ChatTitles

    private fun show(scale: Float = 1f, body: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val store = TitlePreferenceStore(activity)
            assertEquals(TitlePreferences(), store.read())
            runtime = ChatTitles(store.read(), store::write) { _, _ -> error("Unexpected request") }
            runBlocking { themePreferenceStore(activity).setUiStyle(UiStyle.HYPER) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = scale == 1f) { ChatTitleSettings(runtime, sampleCatalog, {}, {}) }
                }
            } })
            settle()
            body(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun settle() { rule.mainClock.advanceTimeBy(800); rule.waitForIdle() }
    private fun click(text: String, picker: String? = null, saved: (TitlePreferences) -> Boolean) {
        if (picker == null) rule.onNodeWithText(text).performScrollTo().performClick()
        else rule.chooseSetting(picker, text)
        rule.waitUntil(5000) { saved(runtime.preferences.value) }
        settle()
    }
    private fun capture(name: String, sheet: Boolean = false) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "titles-$name.png").outputStream().use {
            val target = if (sheet) rule.modalCaptureTarget() else rule.onRoot()
            check(target.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun titleOptionsPersistSeparatelyFromChatModelAndResetToOff() = show { activity ->
        rule.onNodeWithText("标题模型").assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.titles_note)).assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.titles_hint)).assertExists()
        click("自动生成标题") { it.enabled }
        rule.onNodeWithText(activity.getString(R.string.titles_note)).assertExists()
        rule.onNodeWithText(activity.getString(R.string.titles_content)).assertDoesNotExist()
        capture("dark")
        click("高", "推理强度") { it.reasoning == "high" }
        click("标题模型") { true }
        rule.onNodeWithText("disabled").assertDoesNotExist()
        rule.onNodeWithText("image").assertDoesNotExist()
        capture("models", sheet = true)
        rule.onNodeWithText("Compact").performClick()
        rule.waitUntil(5000) { runtime.preferences.value.model == secondary }
        settle()
        assertEquals(TitlePreferences.AUTO_EFFORT, runtime.preferences.value.reasoning)
        click("中", "推理强度") { it.reasoning == "medium" }
        click("12 字", "标题长度上限") { it.length == 12 }
        click(activity.getString(R.string.titles_reply)) { it.includeReply }
        rule.onNodeWithText(activity.getString(R.string.titles_reply_hint)).assertExists()
        rule.onNodeWithText(activity.getString(R.string.titles_hint)).assertDoesNotExist()
        assertEquals(TitlePreferences(true, secondary, "medium", true, 12), TitlePreferenceStore(activity).read())
        assertEquals(primary, sampleCatalog.bindings.activeChatModelRef)
        click("标题模型") { true }
        rule.onNodeWithText("跟随对话模型").performClick()
        rule.waitUntil(5000) { runtime.preferences.value.model == null }
        settle()
        assertEquals("medium", TitlePreferenceStore(activity).read().reasoning)
        rule.onNodeWithText("恢复默认").assertIsDisplayed().performClick()
        rule.waitUntil(5000) { runtime.preferences.value == TitlePreferences() }
        settle()
        rule.onNodeWithText("标题模型").assertDoesNotExist()
        assertEquals(TitlePreferences(), TitlePreferenceStore(activity).read())
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun longLabelsAndLastOptionsAreReachableWithLargeText() = show(1.55f) { activity ->
        click("Generate titles automatically") { it.enabled }
        click("40", "Character limit") { it.length == 40 }
        click(activity.getString(R.string.titles_reply)) { it.includeReply }
        capture("large")
        rule.onNodeWithText("Reset").assertIsDisplayed()
        rule.onNodeWithText(activity.getString(R.string.titles_note)).performScrollTo().assertIsDisplayed()
        capture("reset")
        assertEquals(TitlePreferences(enabled = true, length = 40, includeReply = true), TitlePreferenceStore(activity).read())
    }
}
