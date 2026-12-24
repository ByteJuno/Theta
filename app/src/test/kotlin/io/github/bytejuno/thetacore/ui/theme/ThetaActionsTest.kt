package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w400dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThetaActionsTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun screen(style: UiStyle, content: @Composable () -> Unit, check: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            activity.setContentView(ComposeView(activity).apply { setContent { ThetaTheme(content = content) } })
            rule.waitForIdle()
            check(activity)
        } finally { controller.pause().stop().destroy() }
    }

    /** Miuix drops the click semantics of a disabled control, so the shared layer has to say it. */
    @Test
    fun everyActionReportsDisabledAndIgnoresTouchInBothStyles() {
        val labels = listOf("Text", "Icon", "Primary", "Tonal", "Secondary", "Menu")
        for (style in UiStyle.entries) {
            var clicks by mutableIntStateOf(0)
            var enabled by mutableStateOf(false)
            screen(style, {
                val tap = { clicks++; Unit }
                Column {
                    ThetaTextButton(tap, enabled = enabled) { Text("Text") }
                    ThetaIconButton(tap, enabled = enabled) { Icon(painterResource(R.drawable.ic_chat_stop), "Icon") }
                    ThetaPrimaryButton(tap, enabled = enabled) { Text("Primary") }
                    ThetaTonalButton(tap, enabled = enabled) { Text("Tonal") }
                    ThetaSecondaryButton(tap, enabled = enabled) { Text("Secondary") }
                    ThetaMenuItem({ Text("Menu") }, tap, enabled = enabled)
                }
            }) {
                fun node(label: String) = rule.onNode(hasText(label) or hasContentDescription(label))
                for (label in labels) node(label).assertIsNotEnabled().performTouchInput { click() }
                rule.runOnIdle { assertEquals("$style", 0, clicks); enabled = true }
                for (label in labels) node(label).assertIsEnabled().assertHasClickAction().performClick()
                rule.runOnIdle { assertEquals("$style", labels.size, clicks) }
            }
        }
    }

    @Test
    fun searchFieldClearsAndHidesTheClearButtonWhenEmptyInBothStyles() {
        for (style in UiStyle.entries) {
            var query by mutableStateOf("")
            screen(style, { ThetaSearchField(query, { query = it }, "Find a chat") }) { activity ->
                val clear = activity.getString(R.string.chat_search_clear)
                rule.onNodeWithText("Find a chat", useUnmergedTree = true).assertIsDisplayed()
                rule.onNodeWithContentDescription(clear).assertDoesNotExist()
                rule.onNode(hasSetTextAction()).performTextInput("lake")
                rule.onNodeWithContentDescription(clear).assertHasClickAction().performClick()
                rule.runOnIdle { assertEquals("$style", "", query) }
                rule.onNodeWithContentDescription(clear).assertDoesNotExist()
            }
        }
    }
}
