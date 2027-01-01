package io.github.bytejuno.thetacore.chat

import org.junit.Assert.*
import org.junit.Test

class ResultTextTest {
    @Test fun shortSelectionsStayTogetherUnlessThereAreTooManyLines() {
        assertFalse("短结果".needsResultSlices())
        assertFalse("x".repeat(4096).needsResultSlices())
        assertFalse((1..200).joinToString("\n") { "result line $it" }.needsResultSlices())
        assertTrue("x".repeat(4097).needsResultSlices())
        assertTrue("\n".repeat(4096).needsResultSlices())
    }

    @Test fun boundariesKeepSurrogatePairsAndCrLfTogetherWithoutLosingBlankLines() {
        val stride = "a".repeat(4097).resultBoundary(1)
        val prefix = "a".repeat(stride - 1)
        for (text in listOf("", "a", prefix + "😀b", prefix + "\r\n", prefix + "\r\nb",
            "\n".repeat(8192), "\r\n".repeat(3000), "x".repeat(2 * 1024 * 1024),
            "a\n\n段落😀\r\n".repeat(2000) + "尾\n")) {
            val slices = text.resultSliceCount()
            var start = 0
            repeat(slices) { index ->
                assertEquals(start, text.resultBoundary(index))
                val end = text.resultBoundary(index + 1)
                assertTrue(end - start in 1..(2 * stride))
                assertFalse(text[start].isLowSurrogate())
                assertFalse(text[end - 1].isHighSurrogate())
                assertFalse(text[end - 1] == '\r' && text.getOrNull(end) == '\n')
                val raw = text.substring(start, end)
                val expected = when {
                    end == text.length -> raw
                    raw.endsWith("\r\n") -> raw.dropLast(2)
                    else -> raw.removeSuffix("\n")
                }
                assertEquals(expected, text.resultSlice(index))
                start = end
            }
            assertEquals(text.length, start)
        }
    }
}
