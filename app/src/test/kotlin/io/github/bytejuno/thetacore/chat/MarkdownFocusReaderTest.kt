package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.markdown.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkdownFocusReaderTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun render(content: @Composable () -> Unit, check: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme {
                    CompositionLocalProvider(LocalDensity provides Density(1f, 1.4f)) {
                        Box(Modifier.fillMaxSize()) { Column(Modifier.width(300.dp)) { content() } }
                    }
                }
            } })
            check(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun copied(activity: ComponentActivity): String? =
        (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString()

    @Test fun tallCodeScrollsAndFullScreenCopyPreservesTheOriginal() {
        val payload = "val example = 1234; ".repeat(10) + "\n" + "println(42)\n".repeat(90)
        render({ ChatCodeBlockCard(MarkdownBlock.Code(payload, "kt")) }) { activity ->
            val axis = SemanticsProperties.VerticalScrollAxisRange
            val box = rule.onNode(SemanticsMatcher.keyIsDefined(axis), useUnmergedTree = true)
            assertTrue(box.fetchSemanticsNode().boundsInRoot.height <= 264f)
            assertTrue(box.fetchSemanticsNode().config[axis].maxValue() > 0f)
            box.performTouchInput { swipeUp() }
            rule.waitForIdle()
            val offset = box.fetchSemanticsNode().config[axis].value()
            assertTrue(offset > 0f)
            rule.onNodeWithContentDescription(activity.getString(R.string.focus_open_code)).performClick()
            rule.onNodeWithContentDescription(activity.getString(R.string.markdown_copy_code)).performClick()
            rule.runOnIdle { assertEquals(payload, copied(activity)) }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_close)).performClick()
            assertEquals(offset, box.fetchSemanticsNode().config[axis].value(), 1f)
        }
    }

    @Test fun shortCodeDoesNotReserveTheFullViewport() {
        render({ ChatCodeBlockCard(MarkdownBlock.Code("short", "")) }) {
            val axis = SemanticsProperties.VerticalScrollAxisRange
            val node = rule.onNode(SemanticsMatcher.keyIsDefined(axis), useUnmergedTree = true).fetchSemanticsNode()
            assertEquals(0f, node.config[axis].maxValue(), 0f)
            assertTrue(node.boundsInRoot.height < 120f)
        }
    }

    @Test fun onlyWideTableOffersRowReaderAndCopyOmitsHiddenDestinations() {
        val text = "| A | B |\n|---|---|\n| a | b |\n\n" +
            "| Name | Count | State | More |\n|---|---|---|---|\n" +
            "| [One](https://example.com/private) | 3 | **OK** | [Two](javascript:bad) |"
        render({ MarkdownText(text) }) { activity ->
            val label = activity.getString(R.string.focus_open_table)
            rule.waitUntil(5000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(label).performClick()
            rule.onNodeWithText(activity.getString(R.string.focus_table_row, 1, 1)).assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.focus_copy_table)).performClick()
            rule.runOnIdle { assertEquals("Name\tCount\tState\tMore\nOne\t3\tOK\tTwo", copied(activity)) }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_close)).performClick()
            rule.onNodeWithText(label).assertIsDisplayed()
        }
    }
}
