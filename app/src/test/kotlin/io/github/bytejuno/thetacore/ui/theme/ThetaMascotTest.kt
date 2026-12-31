package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThetaMascotTest {
    private var durationScale = 1f

    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createEmptyComposeRule(
        effectContext = object : MotionDurationScale {
            override val scaleFactor: Float get() = durationScale
        },
    )

    @Test fun mascotKeepsTransparentCornersAndContrastingEyesAtMenuAndAboutSizes() {
        val context = RuntimeEnvironment.getApplication()
        for (dark in listOf(false, true)) {
            val icon = requireNotNull(context.getDrawable(thetaMascotResource(dark)))
            for (size in listOf(20, 88)) {
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                icon.setBounds(0, 0, size, size)
                icon.draw(Canvas(bitmap))
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(0, 0))
                val face = Color.red(bitmap.getPixel(size / 2, size / 2))
                val eye = Color.red(bitmap.getPixel(size * 36 / 80, size * 43 / 80))
                assertTrue(if (dark) face - eye > 80 else eye - face > 80)
            }
        }
    }

    @Test fun notificationMaskKeepsTheEyesTransparentAfterTinting() {
        val icon = requireNotNull(RuntimeEnvironment.getApplication().getDrawable(R.drawable.ic_theta_thinking))
        val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, 80, 80)
        icon.draw(Canvas(bitmap))
        assertEquals(255, Color.alpha(bitmap.getPixel(40, 42)))
        assertEquals(0, Color.alpha(bitmap.getPixel(36, 44)))
        assertEquals(0, Color.alpha(bitmap.getPixel(52, 43)))
    }

    @Test fun activeMascotPoseMatchesSplashHopAndBlinkAndSettlesAtZeroAmplitude() {
        val rest = thetaMascotPose(0f)
        assertEquals(0f, rest.translateY, 0.001f)
        assertEquals(1f, rest.scaleX, 0.001f)
        assertEquals(1f, rest.scaleY, 0.001f)
        assertEquals(0f, rest.antennaRotation, 0.001f)
        assertEquals(1f, rest.eyeScaleY, 0.001f)

        val peak = thetaMascotPose(228f)
        assertEquals(-15f, peak.translateY, 0.001f)

        val antennaPeak = thetaMascotPose(378f)
        assertEquals(21f, antennaPeak.antennaRotation, 0.001f)

        val landing = thetaMascotPose(384f)
        assertEquals(1.13f, landing.scaleX, 0.001f)
        assertEquals(0.88f, landing.scaleY, 0.001f)
        assertEquals(0.16f, landing.eyeScaleY, 0.001f)

        val midBlink = thetaMascotPose(1440f)
        assertEquals(0.16f, midBlink.eyeScaleY, 0.001f)

        val settled = thetaMascotPose(228f, amplitude = 0f)
        assertEquals(ThetaMascotPose(), settled)
    }

    @Test fun greetingsIdleAndWorkHaveDistinctExpressionsAndSettleBetweenMoves() {
        val rest = ThetaMascotPose()
        assertEquals(MascotMove.WINK, mascotRoutine(MascotSpot.DRAWER, false).first())
        assertEquals(MascotMove.GREET, mascotRoutine(MascotSpot.WELCOME, false).first())
        assertEquals(MascotMove.WORK, mascotRoutine(MascotSpot.DRAWER, true).first())
        assertTrue(mascotGesture(MascotMove.GLANCE, .23f).lookX > 4f)
        assertTrue(mascotGesture(MascotMove.GLANCE, .7f).lookX < -4f)
        val wink = mascotGesture(MascotMove.WINK, .4f)
        assertEquals(1f, wink.eyeScaleY, .001f)
        assertTrue(wink.wink > .95f && wink.sparkle > .95f)
        assertTrue(mascotGesture(MascotMove.STRETCH, .32f).scaleY < .95f)
        assertTrue(mascotGesture(MascotMove.BOUNCE, .38f).translateY < -4f)
        assertTrue(mascotGesture(MascotMove.SHIMMY, .125f).tilt > 8f)
        for (move in MascotMove.entries) for (direction in listOf(-1f, 1f)) {
            assertEquals(rest, mascotGesture(move, 0f, direction))
            assertEquals(rest, mascotGesture(move, 1f, direction))
            for (i in 0..500) {
                val frame = mascotGesture(move, i / 500f, direction)
                assertTrue(frame.eyeScaleY in .1f..1f && frame.wink in 0f..1f)
                assertTrue(frame.glow in 0f..1f && frame.sparkle in 0f..1f)
                assertTrue(frame.tilt in -10.1f..10.1f && frame.antennaRotation in -28f..28f)
                assertTrue(frame.scaleX in .9f..1.1f && frame.scaleY in .85f..1.08f)
            }
        }
    }

    @Test fun tappingChangesTheDrawingWithoutMovingTheTargetAndInactivePagesGoQuiet() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val animation = MascotAnimation()
            var activePage by mutableStateOf(true)
            var busy by mutableStateOf(false)
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme { CompositionLocalProvider(LocalThetaPageActive provides activePage) {
                    PlayfulThetaMascot(MascotSpot.WELCOME, Modifier.size(72.dp), active = busy, animation = animation)
                } }
            } })
            val mascot = rule.onNodeWithContentDescription(activity.getString(R.string.mascot_play))
            val bounds = mascot.assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
            rule.mainClock.autoAdvance = false
            mascot.performTouchInput { click() }
            rule.runOnIdle { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
            rule.mainClock.advanceTimeBy(300)
            val midHop = rule.runOnIdle { animation.pose }
            assertTrue("Tap must produce a lifted, sparkling pose: $midHop", midHop.translateY < -1f && midHop.sparkle > .5f)
            rule.mainClock.advanceTimeBy(800)
            val after = rule.runOnIdle { animation.pose }
            assertEquals(ThetaMascotPose(), after)
            // The test animation clock does not drive Android's window compositor. Draw the
            // sampled frames with the real renderer into independent native bitmaps instead.
            fun pixels(pose: ThetaMascotPose, dark: Boolean): IntArray {
                val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
                val canvas = androidx.compose.ui.graphics.Canvas(bitmap.asImageBitmap())
                CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(80f, 80f)) {
                    drawThetaMascot(dark, buildThetaMascotBodyPath(), pose)
                }
                return IntArray(80 * 80).also { bitmap.getPixels(it, 0, 80, 0, 0, 80, 80) }
            }
            for (dark in listOf(false, true)) {
                val up = pixels(midHop, dark)
                val rest = pixels(after, dark)
                assertTrue(up.indices.count { up[it] != rest[it] } > 200)
                assertTrue(Color.alpha(up[40 * 80 + 40]) > 230)
                assertEquals(Color.TRANSPARENT, up.first())
            }
            assertEquals(bounds, mascot.fetchSemanticsNode().boundsInRoot)
            rule.mainClock.autoAdvance = true
            rule.runOnIdle { activePage = false }
            mascot.assertDoesNotExist()
            rule.runOnIdle { activePage = true; busy = true }
            mascot.assertHasClickAction()
            durationScale = 0f
            rule.runOnIdle { busy = false }
            mascot.assertDoesNotExist()
        } finally {
            durationScale = 1f
            rule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
        }
    }

    @Test fun mascotRendersInLightDarkAndReducedMotionWithoutBlocking() {
        durationScale = 1f
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var dark by mutableStateOf(false)
            var active by mutableStateOf(false)
            activity.setContentView(
                ComposeView(activity).apply {
                    setContent {
                        ThetaTheme(systemDark = dark) {
                            ThetaMascot(Modifier.size(30.dp), active = active)
                        }
                    }
                },
            )
            rule.waitForIdle()
            rule.runOnIdle { dark = true }
            rule.waitForIdle()

            // Animated state in dark & light themes with reduced motion disabled.
            rule.mainClock.autoAdvance = false
            rule.runOnIdle { active = true }
            rule.mainClock.advanceTimeBy(250L)
            rule.runOnIdle { dark = false }
            rule.mainClock.advanceTimeBy(250L)

            // Reduced motion falls back immediately without blocking waitForIdle().
            durationScale = 0f
            rule.mainClock.autoAdvance = true
            rule.runOnIdle { active = true; dark = true }
            rule.waitForIdle()
            rule.runOnIdle { active = false; dark = false }
            rule.waitForIdle()
        } finally {
            rule.mainClock.autoAdvance = true
            durationScale = 1f
            controller.pause().stop().destroy()
        }
    }
}
