package io.github.bytejuno.thetacore

import android.app.Application
import android.graphics.drawable.AnimatedVectorDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class StartupHopTest {
    @Test fun onlyWaitsForTheUnplayedPartOfTheHop() {
        val start = Instant.EPOCH
        val duration = Duration.ofMillis(600)
        assertEquals(380L, remainingHopMs(start, duration, start.plusMillis(220)))
        assertEquals(0L, remainingHopMs(start, duration, start.plusMillis(800)))
        assertEquals(0L, remainingHopMs(null, duration, start))
        assertEquals(0L, remainingHopMs(start, null, start))
        assertEquals(600L, remainingHopMs(start, Duration.ofSeconds(3), start.minusMillis(50)))
    }

    @Test @Config(qualifiers = "notnight")
    fun blueMascotOnWhite() = verifyMascot(0xff2554c7.toInt(), 0xffffffff.toInt())

    @Test @Config(qualifiers = "night")
    fun whiteMascotWithBlueEyes() = verifyMascot(0xffffffff.toInt(), 0xff2554c7.toInt())

    private fun verifyMascot(body: Int, eyes: Int) {
        val context = RuntimeEnvironment.getApplication()
        assertEquals(body, context.getColor(R.color.splash_body))
        assertEquals(eyes, context.getColor(R.color.splash_eyes))
        assertTrue(context.getDrawable(R.drawable.ic_theta_splash) is AnimatedVectorDrawable)
    }
}
