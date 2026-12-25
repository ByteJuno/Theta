package io.github.bytejuno.thetacore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupHopTest {
    @Test fun startsAtRestAndSettlesBeforeExit() {
        assertEquals(HopFrame(0f, 0f, 1f), startupHopFrame(0f))
        val end = startupHopFrame(HOP_DURATION_MS.toFloat())
        assertEquals(0f, end.lift, .0001f)
        assertEquals(0f, end.stretch, .0001f)
        assertEquals(0f, end.alpha, .0001f)
    }

    @Test fun anticipationFlightLandingAndSmallRebound() {
        assertTrue(startupHopFrame(40f).stretch < 0f)
        val apex = startupHopFrame(200f)
        assertEquals(.125f, apex.lift, .0001f)
        assertEquals(0f, startupHopFrame(320f).lift, .0001f)
        assertTrue(startupHopFrame(344f).stretch < 0f)
        assertTrue(startupHopFrame(402f).lift in .01f.. .02f)
    }

    @Test fun exitOnlyFadesAfterLandingAndNeverReappears() {
        var alpha = 1f
        for (ms in 0..HOP_DURATION_MS.toInt()) {
            val frame = startupHopFrame(ms.toFloat())
            assertTrue(frame.alpha in 0f..alpha)
            if (ms <= 360) assertEquals(1f, frame.alpha, 0f)
            alpha = frame.alpha
        }
    }
}
