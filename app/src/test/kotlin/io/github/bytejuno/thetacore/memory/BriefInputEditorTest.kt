package io.github.bytejuno.thetacore.memory

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.File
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
class BriefInputEditorTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun collapsedUsageDistinguishesEstimatesAndValidatesAnEditedLimit() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var limit by mutableStateOf("120000")
            val now = System.currentTimeMillis()
            var book by mutableStateOf(BriefBook(inputs = listOf(BriefInput(now, 405, true),
                BriefInput(now - 90_000_000L, 505, false))))
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.25f)) {
                    ThetaTheme(systemDark = true) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            SettingsCard { BriefInputEditor(book, limit, true) { limit = it } }
                        }
                    }
                }
            } })
            rule.onNode(hasSetTextAction()).assertDoesNotExist()
            rule.onNodeWithText("已用 405 / 120000 Token，含估算").assertExists()
            rule.onNodeWithText("近 24 小时模型输入").performClick()
            val field = rule.onNode(hasSetTextAction())
            field.performTextReplacement("999")
            rule.onAllNodesWithText("请输入 1000", substring = true).assertCountEquals(2)
            field.performTextReplacement("1500")
            rule.onNodeWithText("已用 405 / 1500 Token，含估算").assertExists()
            field.performTextReplacement("10000000")
            rule.runOnIdle { assertEquals("1500", limit) }
            System.getenv("THETA_UI_EVIDENCE")?.let { folder ->
                val directory = File(folder)
                check(directory.mkdirs() || directory.isDirectory)
                File(directory, "brief-input.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.runOnIdle { book = book.copy(inputs = listOf(BriefInput(now, 113, false))) }
            rule.onNodeWithText("已用 113 / 1500 Token").assertExists()
            rule.onNodeWithText("近 24 小时模型输入").performClick()
            rule.onNode(hasSetTextAction()).assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
