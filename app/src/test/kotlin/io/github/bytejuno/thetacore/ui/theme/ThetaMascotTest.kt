package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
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
