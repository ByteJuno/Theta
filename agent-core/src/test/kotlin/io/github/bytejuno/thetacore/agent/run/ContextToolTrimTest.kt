package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*
import org.junit.Test
import kotlin.test.*

class ContextToolTrimTest {
    private fun call(index: Int) = toolCallPart(
        callBinding("test", "request", null, index, "wire-$index"), "read", "{}"
    )

    @Test fun trimsOnlyOldResultsAndPreservesParallelPairing() {
        val first = call(0)
        val second = call(1)
        val large = "head" + "x".repeat(2000) + "tail"
        val old = toolResultPart(first.binding.callId, large, isError = true)
        val recent = toolResultPart(second.binding.callId, large)
        val history = listOf(
            message(Role.USER, textPart(large)),
            message(Role.ASSISTANT, first, second),
            message(Role.TOOL, old, recent, cacheBreakpoint = true),
            message(Role.ASSISTANT, textPart(large)),
        )
        val view = trimContextTools(history, 9, 1)
        validateHistory(view)
        for (i in listOf(0, 1, 3)) assertSame(history[i], view[i])
        assertTrue(view[2].cacheBreakpoint)
        val result = view[2].parts.first() as ContentPart.ToolResult
        assertEquals("head…tail", result.text)
        assertTrue(result.isError)
        assertSame(recent, view[2].parts.last())
        assertSame(old, history[2].parts.first())
        assertEquals(large, old.text)
        assertSame(view, trimContextTools(view, 9, 1))
    }

    @Test fun sharesBudgetAcrossTextAndRetainsMediaInPlace() {
        val call = call(0)
        val image = mediaPart(MediaKind.IMAGE, blobRef("photo", "image/png", 12))
        val parts = listOf(textPart("a😀bcdef"), image, textPart("second"))
        val history = listOf(message(Role.ASSISTANT, call),
            message(Role.TOOL, toolResultPart(call.binding.callId, parts)))
        val view = trimContextTools(history, 6, 0)
        validateHistory(view)
        val result = view.last().parts.single() as ContentPart.ToolResult
        assertEquals("a…f\n…", result.text)
        assertEquals(image, result.content[1])
        assertEquals(parts, (history.last().parts.single() as ContentPart.ToolResult).content)
    }

    @Test fun returnsOriginalListWhenDisabledWithinLimitOrProtected() {
        val call = call(0)
        val history = listOf(message(Role.ASSISTANT, call),
            message(Role.TOOL, toolResultPart(call.binding.callId, "12345")))
        assertSame(history, trimContextTools(history, 0, 0))
        assertSame(history, trimContextTools(history, 5, 0))
        assertSame(history, trimContextTools(history, 1, 1))
        val tiny = trimContextTools(history, 1, 0)
        assertEquals("…", (tiny.last().parts.single() as ContentPart.ToolResult).text)
    }
}
