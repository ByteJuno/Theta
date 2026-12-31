package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.ui.LocalThetaPairing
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
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HostPairingTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun materialReview() = exercise(UiStyle.MATERIAL3)
    @Test fun hyperReview() = exercise(UiStyle.HYPER)

    private fun exercise(style: UiStyle) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val view = ComposeView(activity)
            activity.setContentView(view)
            val accepted = mutableListOf<String>()
            view.setContent {
                ThetaTheme {
                    checkNotNull(LocalThetaPairing.current).Actions(true,
                        { if (it == "private-payload") "example.test" else null }, { accepted.add(it) })
                }
            }
            fun press(id: Int) = rule.onNodeWithText(activity.getString(id)).performClick()
            rule.onNodeWithText(activity.getString(R.string.pair_scan)).assertIsDisplayed()
            press(R.string.pair_paste)
            rule.onNode(hasSetTextAction()).performTextInput("invalid")
            press(R.string.pair_review)
            rule.onNodeWithText(activity.getString(R.string.pair_invalid)).assertExists()
            repeat(2) { step ->
                if (step == 1) press(R.string.pair_paste)
                rule.onNode(hasSetTextAction()).performTextReplacement("private-payload")
                press(R.string.pair_review)
                rule.onNodeWithText("example.test").assertIsDisplayed()
                rule.onNodeWithText("private-payload").assertDoesNotExist()
                assertEquals(0, accepted.size)
                press(if (step == 0) R.string.cancel else R.string.pair_connect)
                rule.waitForIdle()
            }
            assertEquals(listOf("private-payload"), accepted)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
