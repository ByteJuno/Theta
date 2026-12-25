package io.github.bytejuno.thetacore.agent.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaxOutputTokensPolicyTest {
    @Test fun preservesNullAndAppliesHalfWindowAndRoomClamping() {
        assertNull(MaxOutputTokensPolicy.resolveOutboundMaxOutputTokens(null, 128_000L, 1_000L))
        assertEquals(
            8_192,
            MaxOutputTokensPolicy.resolveOutboundMaxOutputTokens(8_192, 128_000L, 10_000L),
        )
        // Requested >= window caps at window / 2
        assertEquals(
            16_000,
            MaxOutputTokensPolicy.resolveOutboundMaxOutputTokens(40_000, 32_000L, 4_000L),
        )
        // Huge prompt leaves narrow room -> clamped down while respecting minFloor
        val clamped = MaxOutputTokensPolicy.resolveOutboundMaxOutputTokens(16_384, 32_000L, 27_000L * 4L, minFloor = 16)
        assertEquals(1_024, clamped)
        val tiny = MaxOutputTokensPolicy.resolveOutboundMaxOutputTokens(8, 32_000L, 1_000L, minFloor = 16)
        assertEquals(16, tiny)
        assertTrue((clamped ?: 0) >= 16)
    }
}
