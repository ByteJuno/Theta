package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiParameters
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderConnectionsV3ExtraBodyTest {
    @Test fun v3RoundTripKeepsProviderAndModelExtraBodyAndCatalogMaxOutputSeparate() {
        val connection = ProviderConnection(
            providerId = "relay",
            displayName = "Relay",
            baseUrl = "https://example.invalid/v1",
            extraBodyJson = """{"user":"provider","nested":{"keep":1,"override":"p"},"enable_thinking":true}""",
        )
        val modelWithCatalogOnly = EnabledModel(
            modelId = "m-catalog",
            parameters = OpenAiParameters(maxOutputTokens = null, reasoningLevel = "high"),
            catalogMaxOutputTokens = 16_384,
            extraBodyJson = """{"nested":{"override":"m"},"top_k":40}""",
        )
        val modelWithOverrideAndOff = EnabledModel(
            modelId = "m-override",
            parameters = OpenAiParameters(maxOutputTokens = 4_096, reasoningLevel = "off"),
            catalogMaxOutputTokens = 16_384,
            extraBodyJson = """{"thinking_budget":2048,"nested":{"override":"off"}}""",
        )
        val modelWithEmptyLevels = EnabledModel(
            modelId = "m-no-reasoning",
            parameters = OpenAiParameters(maxOutputTokens = null, reasoningLevel = null),
            reasoningLevels = emptyList(),
            catalogMaxOutputTokens = 8_192,
        )
        val original = ConnectionsRecord(
            providers = listOf(ConnectionRecord(connection, listOf(modelWithCatalogOnly, modelWithOverrideAndOff, modelWithEmptyLevels), "sk-test")),
            bindings = ModelBindings(activeChatModelRef = ModelRef("relay", "m-catalog")),
        )

        val encoded = ProviderConnectionsCodec.encode(original)
        val decoded = ProviderConnectionsCodec.decode(encoded)
        val record = decoded.providers.single()

        assertEquals(connection.extraBodyJson, record.connection.extraBodyJson)
        val m1 = record.models[0]
        assertNull(m1.parameters.maxOutputTokens)
        assertEquals(16_384, m1.catalogMaxOutputTokens)
        assertEquals(16_384, m1.effectiveMaxOutputTokens)
        val snap1 = record.snapshot(m1)
        assertEquals(16_384, snap1.settings.parameters.maxOutputTokens)
        assertEquals(JsonPrimitive("provider"), snap1.settings.extraBody["user"])
        assertEquals(JsonPrimitive(40), snap1.settings.extraBody["top_k"])
        assertEquals(JsonPrimitive(true), snap1.settings.extraBody["enable_thinking"])
        val nested1 = snap1.settings.extraBody["nested"] as JsonObject
        assertEquals(JsonPrimitive(1), nested1["keep"])
        assertEquals(JsonPrimitive("m"), nested1["override"])

        // Override wins over catalogMaxOutputTokens; reasoning="off" strips thinking keys recursively.
        val m2 = record.models[1]
        assertEquals(4_096, m2.parameters.maxOutputTokens)
        assertEquals(16_384, m2.catalogMaxOutputTokens)
        val snap2 = record.snapshot(m2)
        assertEquals(4_096, snap2.settings.parameters.maxOutputTokens)
        assertNull(snap2.settings.extraBody["enable_thinking"])
        assertNull(snap2.settings.extraBody["thinking_budget"])
        assertEquals(JsonPrimitive("off"), (snap2.settings.extraBody["nested"] as JsonObject)["override"])

        // Empty reasoningLevels also strips thinking keys.
        val snap3 = record.snapshot(record.models[2])
        assertEquals(8_192, snap3.settings.parameters.maxOutputTokens)
        assertNull(snap3.settings.extraBody["enable_thinking"])
    }
}
