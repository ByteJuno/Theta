package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.ledger.ArgumentsValidator
import io.github.bytejuno.thetacore.agent.ledger.Effect
import io.github.bytejuno.thetacore.agent.ledger.ModelResultText
import io.github.bytejuno.thetacore.agent.ledger.OutputPart
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.ledger.ToolOutputNormalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    @Test fun deepestTrimKeepsOriginalRetrievalFooterOrExplicitlyMissingAlias() {
        for (alias in listOf("host_blob_read", "r".repeat(64), null)) {
            val output = ToolOutputNormalizer.normalize(listOf(OutputPart.Text("FAIL: " + "a😀\\\"\n".repeat(9000))),
                null, true, Effect.UNKNOWN, null, ArgumentsValidator { _, _ -> true }, alias)
            val encoded = ModelResultText.encode(Status.FAILED, Effect.UNKNOWN, output.text)
            val c = call(0)
            val result = toolResultPart(c.binding.callId, encoded, isError = true)
            val history = listOf(message(Role.ASSISTANT, c), message(Role.TOOL, result))
            for (limit in listOf(4096, 1024, 512)) {
                val view = trimContextTools(history, limit, 0)
                validateHistory(view)
                val trimmed = view.last().parts.single() as ContentPart.ToolResult
                assertTrue(trimmed.text.length <= limit)
                assertTrue(trimmed.isError)
                val json = Json.parseToJsonElement(trimmed.text).jsonObject
                assertEquals("failed", json.getValue("status").jsonPrimitive.content)
                assertEquals("unknown", json.getValue("effect").jsonPrimitive.content)
                val body = json.getValue("message").jsonPrimitive.content
                assertTrue(body.startsWith("FAIL: "))
                assertTrue(body.endsWith(output.truncationNotice))
                assertContains(body, output.stored.raw.id)
                if (alias == null) assertFalse(body.contains("Retrieve with"))
                else assertContains(body, "Retrieve with $alias(id=\"${output.stored.raw.id}\", offset=0)")
                assertEquals(trimmed.text, trimmed.text.toByteArray().decodeToString())
                assertSame(view, trimContextTools(view, limit, 0))
            }
            assertEquals(encoded, result.text)
        }
    }

    @Test fun escapedEnvelopesStayParseableAtEveryCutWithoutInventingBlobAccess() {
        val c = call(0)
        val text = ModelResultText.encode(Status.SUCCEEDED, Effect.APPLIED, "start" + "\u0001\n\\\"😀".repeat(300) + "end")
        val history = listOf(message(Role.ASSISTANT, c), message(Role.TOOL, toolResultPart(c.binding.callId, text)))
        for (limit in 490..550) {
            val part = trimContextTools(history, limit, 0).last().parts.single() as ContentPart.ToolResult
            val body = Json.parseToJsonElement(part.text).jsonObject.getValue("message").jsonPrimitive.content
            assertTrue(part.text.length <= limit)
            assertTrue(body.startsWith("start") && body.endsWith("end"))
            assertFalse(body.contains("Retrieve with"))
            assertEquals(body, body.toByteArray().decodeToString())
        }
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
