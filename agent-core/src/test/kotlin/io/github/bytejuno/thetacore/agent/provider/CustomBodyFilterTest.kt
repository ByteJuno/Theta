package io.github.bytejuno.thetacore.agent.provider

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomBodyFilterTest {
    @Test fun parseRejectsInvalidTypesBlankKeysReservedKeysAndOversize() {
        assertTrue(CustomBodyFilter.parseJsonObject("") is CustomBodyFilter.ParseResult.Valid)
        assertEquals(
            CustomBodyFilter.InvalidReason.NotJsonObject,
            (CustomBodyFilter.parseJsonObject("[1,2,3]") as CustomBodyFilter.ParseResult.Invalid).reason,
        )
        assertEquals(
            CustomBodyFilter.InvalidReason.BlankKey,
            (CustomBodyFilter.parseJsonObject("""{"  ":1}""") as CustomBodyFilter.ParseResult.Invalid).reason,
        )
        assertEquals(
            CustomBodyFilter.InvalidReason.InvalidJson,
            (CustomBodyFilter.parseJsonObject("""{broken""") as CustomBodyFilter.ParseResult.Invalid).reason,
        )
        assertEquals(
            CustomBodyFilter.InvalidReason.ReservedKey("model"),
            (CustomBodyFilter.parseJsonObject("""{"model":"x"}""", protocol = "openai-chat") as CustomBodyFilter.ParseResult.Invalid).reason,
        )
        assertEquals(
            CustomBodyFilter.InvalidReason.ReservedKey("custom_reasoning"),
            (CustomBodyFilter.parseJsonObject("""{"custom_reasoning":"high"}""", protocol = "openai-chat", reasoningField = "custom_reasoning") as CustomBodyFilter.ParseResult.Invalid).reason,
        )
        val huge = "{\"a\":\"" + "x".repeat(CustomBodyFilter.MAX_JSON_BYTES + 10) + "\"}"
        assertEquals(
            CustomBodyFilter.InvalidReason.TooLarge,
            (CustomBodyFilter.parseJsonObject(huge) as CustomBodyFilter.ParseResult.Invalid).reason,
        )
    }

    @Test fun deepMergeAndThinkingStrippingWorkRecursively() {
        val provider = buildJsonObject {
            put("user", "provider")
            put("enable_thinking", true)
            putJsonObject("extra") {
                put("keep", "p")
                put("override", "p")
                put("thinking_budget", 2048)
            }
        }
        val model = buildJsonObject {
            put("top_k", 40)
            putJsonObject("extra") {
                put("override", "m")
            }
        }
        val merged = CustomBodyFilter.mergeCustomBodies(provider, model)
        assertEquals(JsonPrimitive("provider"), merged["user"])
        assertEquals(JsonPrimitive(40), merged["top_k"])
        val extra = merged["extra"] as JsonObject
        assertEquals(JsonPrimitive("p"), extra["keep"])
        assertEquals(JsonPrimitive("m"), extra["override"])
        assertTrue(CustomBodyFilter.containsThinkingKeys(merged))

        val stripped = CustomBodyFilter.stripThinkingKeys(merged)
        assertFalse(CustomBodyFilter.containsThinkingKeys(stripped))
        assertNull(stripped["enable_thinking"])
        assertNull((stripped["extra"] as JsonObject)["thinking_budget"])
        assertEquals(JsonPrimitive("m"), (stripped["extra"] as JsonObject)["override"])
        assertNotNull(CustomBodyFilter.formatJsonObject("""{"a":1,"b":2}"""))
    }
}
