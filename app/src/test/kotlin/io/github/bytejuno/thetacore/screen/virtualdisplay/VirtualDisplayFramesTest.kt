package io.github.bytejuno.thetacore.screen.virtualdisplay

import org.junit.Assert.*
import org.junit.Test

class VirtualDisplayFramesTest {
    @Test fun unchangedDisplayReusesFrameAndFreshFrameReplacesIt() {
        var now = 0L
        val frames = VirtualDisplayFrames({ now }, { now += 16 })
        val first = CaptureFrame(byteArrayOf(1), 64, 64, false)
        val second = CaptureFrame(byteArrayOf(2), 64, 64, true)
        assertSame(first, frames.capture { first })
        repeat(3) { assertSame(first, frames.capture { null }) }
        assertEquals(0L, now) // A static screen never incurs the first-frame timeout.
        assertSame(second, frames.capture { second })
        assertSame(second, frames.capture { null })
        assertTrue(frames.capture { null }.isLikelyProtectedBlackFrame)
        frames.close()
        assertEquals("SESSION_STOPPED", assertThrows(VirtualDisplayFailure::class.java) { frames.capture { first } }.code)
    }

    @Test fun missingFirstFrameWaitsButCannotReuseAnotherDisplayOrRepopulateAfterClose() {
        var now = 0L; var calls = 0
        val first = CaptureFrame(byteArrayOf(1), 64, 64, false)
        val old = VirtualDisplayFrames({ now }, { now += 16 })
        assertSame(first, old.capture { if (++calls == 3) first else null })
        assertEquals(32L, now)
        old.close()
        val newer = VirtualDisplayFrames({ now }, { now += 16 })
        assertEquals("FRAME_UNAVAILABLE", assertThrows(VirtualDisplayFailure::class.java) { newer.capture { null } }.code)
        assertEquals("SESSION_STOPPED", assertThrows(VirtualDisplayFailure::class.java) {
            newer.capture { newer.close(); first }
        }.code)
        assertEquals("SESSION_STOPPED", assertThrows(VirtualDisplayFailure::class.java) { newer.capture { null } }.code)
    }
    @Test fun previewIsSingleShotAndLeavesNormalCaptureAvailable() {
        var elapsed = 0L
        val frames = VirtualDisplayFrames({ elapsed }, { elapsed += 16 })
        assertEquals("FRAME_UNAVAILABLE", assertThrows(VirtualDisplayFailure::class.java) {
            frames.capture(waitForFirst = false) { null }
        }.code)
        assertEquals(0L, elapsed)
        val image = CaptureFrame(byteArrayOf(5), 64, 64, false)
        assertSame(image, frames.capture { if (elapsed == 0L) null else image })
        assertSame(image, frames.capture(waitForFirst = false) { null })
        assertEquals(16L, elapsed)
    }
}
