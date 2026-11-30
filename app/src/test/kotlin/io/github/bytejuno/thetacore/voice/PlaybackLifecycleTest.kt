package io.github.bytejuno.thetacore.voice

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.ChatState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PlaybackLifecycleTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun switchingDeletingStartingAndDestroyingReleaseThePlayingEngine() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val context = activity.get()
        var state by mutableStateOf(ChatState(sessionId = "first", loading = false))
        var closes = 0
        val reply = message(Role.ASSISTANT, textPart("reply"))
        val factory = { object : SpeechOutput {
            override fun speak(text: String, rate: Float, finished: (Boolean) -> Unit) = Unit
            override fun close() { closes++ }
        } }
        val label = context.getString(R.string.voice_read)
        fun start() {
            compose.waitUntil(5000) { compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(label).performClick()
            compose.onNodeWithContentDescription(context.getString(R.string.voice_stop_read)).assertIsDisplayed()
        }
        try {
            context.setContent { ChatVoicePlayback(state, true, factory) { ReadAloudAction(reply) } }
            start()
            compose.runOnIdle { state = state.copy(sessionId = "second") }
            start()
            compose.runOnIdle { state = state.copy(sessionId = null) }
            compose.runOnIdle { assertEquals(2, closes); state = state.copy(sessionId = "third") }
            start()
            compose.runOnIdle { state = state.copy(active = true) }
            compose.runOnIdle { assertEquals(3, closes); state = state.copy(active = false) }
            start()
        } finally { activity.pause().stop().destroy() }
        assertEquals(4, closes)
    }
}
