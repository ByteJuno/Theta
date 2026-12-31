package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun actualPressAnimatesAndCancelRestoresEveryActionWithoutInvokingIt() {
        for (style in UiStyle.entries) {
            var clicks = 0
            val tap = { clicks++; Unit }
            screen(style, {
                // Test the shared press itself. Android's RippleDrawable is driven by
                // RenderThread, not the Compose clock, and could mask missing feedback.
                CompositionLocalProvider(LocalRippleConfiguration provides null) {
                    Column(Modifier.fillMaxWidth()) {
                        ThetaPrimaryButton(tap) { Text("Save") }
                        ThetaSecondaryButton(tap) { Text("Cancel") }
                        ThetaTonalButton(tap) { Text("Edit") }
                        ThetaTextButton(tap) { Text("Details") }
                        ThetaIconButton(tap) { Icon(painterResource(R.drawable.ic_chat_stop), "Stop") }
                        ThetaAccessoryButton(tap) { Icon(painterResource(R.drawable.ic_chat_stop), "Accessory") }
                        ThetaActionChip(tap) { Text("Action") }
                        ThetaFilterChip(false, tap, "Filter")
                        ThetaMenuItem({ Text("Menu") }, tap)
                    }
                }
            }) {
                rule.mainClock.advanceTimeBy(1000)
                rule.mainClock.autoAdvance = false
                try {
                    val labels = listOf("Save", "Cancel", "Edit", "Details", "Stop", "Accessory", "Action", "Filter", "Menu")
                    for ((index, label) in labels.withIndex()) {
                        val node = rule.onNode(hasText(label) or hasContentDescription(label)).assertIsDisplayed()
                        fun frame() = node.captureToImage().asAndroidBitmap()
                        val bounds = node.fetchSemanticsNode().boundsInRoot
                        val idle = frame()
                        node.performTouchInput { down(center) }
                        rule.mainClock.advanceTimeBy(240)
                        val pressed = frame()
                        assertEquals(bounds, node.fetchSemanticsNode().boundsInRoot)
                        node.performTouchInput { cancel() }
                        rule.mainClock.advanceTimeBy(800)
                        val restored = frame()
                        val delta = idle.difference(pressed)
                        val after = idle.difference(restored)
                        System.getenv("THETA_UI_EVIDENCE")?.let { dir ->
                            listOf(idle, pressed, restored).forEachIndexed { index, bitmap ->
                                File(dir, "press-$style-$label-$index.png").outputStream().use {
                                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                                }
                            }
                        }
                        assertTrue("$style $label needs visible press feedback ($delta)", delta > 255)
                        assertTrue("$style $label should settle after cancellation ($after of $delta)", after < delta / 20 + 32)
                        assertEquals(index, clicks)
                        node.performTouchInput { click() }
                        rule.mainClock.advanceTimeBy(64)
                        assertTrue("$style $label quick tap", idle.difference(frame()) > 255)
                        rule.mainClock.advanceTimeBy(800)
                        assertTrue("$style $label release", idle.difference(frame()) < delta / 20 + 32)
                        assertEquals(index + 1, clicks)
                    }
                } finally { rule.mainClock.autoAdvance = true }
            }
        }
    }

    private fun Bitmap.difference(other: Bitmap): Long {
        assertEquals(width, other.width)
        assertEquals(height, other.height)
        fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
        val a = pixels()
        val b = other.pixels()
        var distance = 0L
        for (i in a.indices) {
            if (a[i] == b[i]) continue
            for (shift in 0..24 step 8) {
                distance += kotlin.math.abs(((a[i] ushr shift) and 255) - ((b[i] ushr shift) and 255))
            }
        }
        return distance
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
