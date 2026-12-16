package io.github.bytejuno.thetacore.settings

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsBackSurfaceTest {
    @get:Rule val rule = createEmptyComposeRule()
    private var gestures by mutableStateOf(BackGestures())
    private var active by mutableStateOf(true)
    private var busy by mutableStateOf(false)
    private var backs = 0
    private var value by mutableFloatStateOf(0f)
    private val body get() = rule.onNodeWithTag("page")
    private fun settle() { rule.mainClock.advanceTimeBy(480); rule.waitForIdle() }

    private fun show(check: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalThetaPageActive provides active, LocalBackGestures provides gestures) {
                    SettingsBackSurface({ backs++ }, !busy) {
                        Column(Modifier.fillMaxSize().testTag("page").verticalScroll(rememberScrollState())) {
                            Slider(value, { value = it }, modifier = Modifier.fillMaxWidth().testTag("slider"))
                            Spacer(Modifier.height(800.dp))
                            Text("Bottom")
                        }
                    }
                }
            } })
            settle()
            check(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun swipe() { body.performTouchInput { swipeRight() }; settle() }

    @Test fun aRightSwipeUsesOnlyTheActiveAndAvailablePageBackAction() = show {
        body.performTouchInput { swipe(center, center + Offset(50f, 0f), 250) }
        body.performTouchInput { swipeLeft() }
        body.performTouchInput { swipeUp() }
        settle()
        rule.onNodeWithText("Bottom").assertIsDisplayed()
        assertEquals(0, backs)
        swipe()
        assertEquals(1, backs)
        rule.runOnIdle { busy = true }; settle(); swipe()
        rule.runOnIdle { busy = false; active = false }; settle(); swipe()
        rule.runOnIdle { active = true; gestures = BackGestures(swipe = false) }; settle(); swipe()
        assertEquals(1, backs)
        rule.runOnIdle { gestures = BackGestures(predictive = false) }; settle(); swipe()
        assertEquals(2, backs)
    }

    @Test fun horizontalSliderLongPressAndInterruptedGesturesStayOnThePage() = show {
        rule.onNodeWithTag("slider").performTouchInput { swipeRight() }
        settle()
        assertTrue(value > .5f)
        body.performTouchInput {
            down(Offset(40f, 150f)); advanceEventTime(900); moveBy(Offset(190f, 0f)); up()
        }
        body.performTouchInput { down(centerLeft); moveBy(Offset(170f, 0f)); cancel() }
        body.performTouchInput {
            down(0, Offset(60f, 175f)); down(1, Offset(120f, 240f))
            moveBy(0, Offset(190f, 0f)); up(1); up(0)
        }
        settle()
        assertEquals(0, backs)
    }

    @Test fun predictiveCancelRestoresThePageAndSystemBackStillWorksWithBothOptionsOff() = show { activity ->
        val dispatcher = activity.onBackPressedDispatcher
        fun frame(progress: Float) = BackEventCompat(0f, 250f, progress, BackEventCompat.EDGE_LEFT)
        fun position() = body.fetchSemanticsNode().boundsInRoot.left
        val resting = position()
        rule.runOnIdle { dispatcher.dispatchOnBackStarted(frame(0f)) }; settle()
        rule.runOnIdle { dispatcher.dispatchOnBackProgressed(frame(.72f)) }; settle()
        assertTrue(position() > resting + 5f)
        rule.runOnIdle { dispatcher.dispatchOnBackCancelled() }; settle()
        assertEquals(resting, position(), .01f)
        assertEquals(0, backs)
        rule.runOnIdle { gestures = BackGestures(false, false) }; settle()
        rule.runOnIdle { dispatcher.dispatchOnBackStarted(frame(0f)) }; settle()
        rule.runOnIdle { dispatcher.dispatchOnBackProgressed(frame(.75f)) }; settle()
        assertEquals(resting, position(), .01f)
        rule.runOnIdle { dispatcher.onBackPressed() }; settle()
        assertEquals(1, backs)
        rule.runOnIdle { busy = true }; settle()
        rule.runOnIdle { dispatcher.onBackPressed() }; settle()
        assertEquals(1, backs)
    }
}
