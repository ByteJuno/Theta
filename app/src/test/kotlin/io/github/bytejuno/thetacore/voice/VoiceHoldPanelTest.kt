package io.github.bytejuno.thetacore.voice

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class VoiceHoldPanelTest {
    @get:Rule val rule = createEmptyComposeRule()

    private class FakeBackend : DictationBackend {
        lateinit var partial: (String) -> Unit
        lateinit var finish: (String?, Int?) -> Unit
        var stops = 0
        var closes = 0
        override fun start(partial: (String) -> Unit, finish: (String?, Int?) -> Unit) {
            this.partial = partial
            this.finish = finish
        }
        override fun stop() { stops++ }
        override fun close() { closes++ }
    }

    @Test fun inlineGeminiVoiceBarDisplaysPreviewAndHandlesDoneAndCancel() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val backends = mutableListOf<FakeBackend>()
            val appended = mutableListOf<String>()
            val dictation = Dictation({ FakeBackend().also(backends::add) }) { appended += it }
            view.setContent {
                ThetaTheme {
                    GeminiInlineVoiceBar(dictation)
                }
            }
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false

            fun pump(ms: Long = 300L) {
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                rule.mainClock.advanceTimeByFrame()
                rule.mainClock.advanceTimeBy(ms)
                rule.mainClock.advanceTimeByFrame()
            }

            // Start tap dictation and emit partial transcript.
            rule.runOnUiThread {
                dictation.start(true)
                backends.last().partial("Check weather tomorrow")
            }
            pump()
            rule.onNodeWithText("Check weather tomorrow").assertIsDisplayed()

            // Tap done/stop control on inline bar.
            rule.onNodeWithContentDescription(activity.getString(R.string.voice_stop_input)).performClick()
            pump(100L)
            assertEquals(1, backends.last().stops)
            assertTrue(dictation.processing)
            rule.runOnUiThread {
                backends.last().finish("Check weather tomorrow", null)
            }
            pump()
            assertFalse(dictation.listening)
            assertEquals(listOf("Check weather tomorrow"), appended)

            // Start again and cancel via inline cancel button.
            rule.runOnUiThread {
                dictation.start(true)
                backends.last().partial("Discard me")
            }
            pump()
            rule.onNodeWithText("Discard me").assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.cancel)).performClick()
            rule.mainClock.autoAdvance = true
            rule.waitForIdle()
            assertFalse(dictation.listening)
            assertEquals(1, backends.last().closes)
            assertEquals(listOf("Check weather tomorrow"), appended)
            assertEquals(0, rule.onAllNodesWithText("Discard me").fetchSemanticsNodes().size)
        } finally {
            rule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
        }
    }
}
