package io.github.bytejuno.thetacore.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MeasuredChatInputTest {
    @Test fun hidesMissingInvalidAndHistoricalUsage() {
        assertNull(measuredChatInput(null, 100, false))
        assertNull(measuredChatInput(12, null, false))
        assertNull(measuredChatInput(-1, 100, false))
        assertNull(measuredChatInput(12, 0, false))
        assertNull(measuredChatInput(12, 100, true))
    }

    @Test fun preservesReportedValuesEvenOverBudget() {
        val usage = requireNotNull(measuredChatInput(125, 100, false))
        assertEquals(125L, usage.input)
        assertEquals(100L, usage.window)
        assertEquals(125, usage.percent)
        assertEquals(0, requireNotNull(measuredChatInput(0, 100, false)).percent)
    }
}
