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
import androidx.compose.ui.test.junit4.createEmptyComposeRule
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
class BriefExclusionsEditorTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun editValidateResetAndClearOnNarrowScreen() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var input by mutableStateOf(BriefExclusionsDraft("com.example.chat"))
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.25f)) {
                    ThetaTheme(systemDark = true) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            SettingsCard { BriefExclusionsEditor(input, true) { input = it } }
                        }
                    }
                }
            } })
            rule.onNode(hasSetTextAction()).assertDoesNotExist()
            rule.onNodeWithText("排除应用通知").performClick()
            val field = rule.onNode(hasSetTextAction())
            field.performTextReplacement("com.example.*")
            rule.onNodeWithText("请填写完整包名", substring = true).assertExists()
            rule.runOnIdle { assertNull(input.packages) }
            field.performTextReplacement("org.example.app，org.example.app\norg.other")
            rule.onNodeWithText("已排除 2 个应用").assertExists()
            val reset = rule.onNodeWithText("恢复默认列表")
            reset.performScrollTo().performClick()
            rule.runOnIdle { assertEquals(DEFAULT_BRIEF_EXCLUSIONS, input.packages) }
            reset.assertIsNotEnabled()
            System.getenv("THETA_UI_EVIDENCE")?.let { folder ->
                val directory = File(folder)
                check(directory.mkdirs() || directory.isDirectory)
                File(directory, "brief-exclusions.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            field.performTextClearance()
            rule.onNodeWithText("已排除 0 个应用").assertExists()
            rule.runOnIdle { assertEquals(emptySet<String>(), input.packages) }
        } finally { controller.pause().stop().destroy() }
    }
}
