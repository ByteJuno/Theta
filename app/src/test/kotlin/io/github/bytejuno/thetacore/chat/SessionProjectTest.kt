package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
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
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SessionProjectTest {
    @get:Rule val rule = createEmptyComposeRule()
    private var group by mutableStateOf(SessionGroup("one", "城市漫步计划", 0, 1, "路线以步行为主，标注沿途的公共交通和休息点。"))
    private val saves = mutableListOf<Triple<String, String, String>>()
    private var accept = true
    private fun show(style: UiStyle, scale: Float, body: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        ProjectWelcome(group, false) { id, before, after ->
                            saves.add(Triple(id, before, after))
                            if (!accept) group = group.copy(instructions = "其他窗口的版本")
                            accept
                        }
                    }
                }
            } })
            rule.onNodeWithText(group.name).performClick()
            rule.waitUntil(10000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            rule.mainClock.advanceTimeBy(850)
            rule.waitForIdle()
            body()
        } finally { controller.pause().stop().destroy() }
    }
    private fun text(value: String) = rule.onNodeWithText(value)
    private fun capture(name: String) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, name).outputStream().use {
            check(rule.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    @Test fun conflictKeepsEditsAndReloadIsExplicit() = show(UiStyle.HYPER, 1f) {
        val initial = group.instructions
        text("保存").assertIsNotEnabled()
        capture("project-editor.png")
        accept = false
        val edit = rule.onNode(hasSetTextAction())
        edit.performTextReplacement("改用公交出行")
        text("保存").performClick()
        rule.waitForIdle()
        edit.assertTextContains("改用公交出行")
        text("保存").assertIsNotEnabled()
        assertEquals(Triple("one", initial, "改用公交出行"), saves.single())
        capture("project-conflict.png")
        text("载入已保存的版本").performScrollTo().performClick()
        edit.assertTextContains("其他窗口的版本")
        accept = true
        text("清空").performClick()
        text("保存").performClick()
        rule.waitForIdle()
        assertEquals(Triple("one", "其他窗口的版本", ""), saves.last())
    }
    @Test fun largeTextKeepsSaveVisibleAndCountsUnicodeCharacters() = show(UiStyle.MATERIAL3, 1.4f) {
        val edit = rule.onNode(hasSetTextAction())
        text("清空").performClick()
        edit.performTextReplacement("🌲".repeat(4001))
        text("保存").assertIsDisplayed().assertIsNotEnabled()
        edit.performTextReplacement("🌲".repeat(4000))
        text("保存").assertIsDisplayed().assertIsEnabled()
        edit.performTextReplacement("  每段路线标注距离和坡度。  ")
        capture("project-large.png")
        text("保存").performClick()
        rule.waitForIdle()
        assertEquals("每段路线标注距离和坡度。", saves.single().third)
    }
}
