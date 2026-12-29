package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.transport.*
import io.github.bytejuno.thetacore.plugin.parseProviderTemplate
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class BuiltinProviderPresetsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun everyPresetAndStarterPassesValidation() {
        assertEquals(17, BuiltinProviderPresets.all.size)
        assertEquals(17, BuiltinProviderPresets.all.map { it.id }.distinct().size)
        assertEquals(mapOf(BuiltinProviderCategory.GLOBAL to 6, BuiltinProviderCategory.CHINA to 9,
            BuiltinProviderCategory.LOCAL to 2), BuiltinProviderPresets.all.groupingBy { it.category }.eachCount())
        BuiltinProviderPresets.all.forEach { preset ->
            val connection = ProviderConnection(preset.id, preset.defaultName, preset.baseUrl,
                preset.protocol, preset.noAuth, preset.compat)
            assertTrue(preset.starterModels.isNotEmpty())
            val models = preset.starterModels.map { starter ->
                EnabledModel(starter.modelId, starter.alias, contextWindow = starter.contextWindow,
                    parameters = OpenAiParameters(maxOutputTokens = starter.maxOutputTokens),
                    reasoningLevels = starter.reasoningLevels)
            }
            val record = ConnectionRecord(connection, models, if (preset.noAuth) "" else "test-key")
            models.forEach { record.snapshot(it).target() }
        }
    }

    @Test fun remoteModelFilterAndContextLabels() {
        listOf("whisper-1", "TTS-1", "text-embedding-3-large", "rerank-v3", "dall-e-3", "omni-moderation-latest").forEach {
            assertTrue(it, isLikelyNonChatModelId(it))
        }
        listOf("gpt-5.4", "claude-sonnet-4-6", "deepseek-chat", "gemini-2.5-pro", "qwen-plus").forEach {
            assertFalse(it, isLikelyNonChatModelId(it))
        }
        mapOf(128_000 to "128K", 200_000 to "200K", 400_000 to "400K", 1_000_000 to "1M",
            131_072 to "131K", 32_768 to "32K").forEach { (tokens, label) -> assertEquals(label, formatContextWindowShort(tokens)) }
    }

    @Test fun v3RoundTripPreservesOptionalFieldsAndOldPayloadDefaults() {
        val connection = ProviderConnection("p", "Provider", "https://example.invalid/v1",
            customHeaders = mapOf("X-Tenant" to "team"), anthropicVersion = "2024-01-01", enabled = false)
        val model = EnabledModel("m", contextWindow = 128_000, extraBodyJson = """{"seed":42}""")
        val record = ConnectionsRecord(listOf(ConnectionRecord(connection, listOf(model), "key")),
            ModelBindings(ModelRef("p", "m")))
        val encoded = ProviderConnectionsCodec.encode(record)
        val decoded = ProviderConnectionsCodec.decode(encoded).providers.single()
        assertFalse(decoded.connection.enabled)
        assertEquals(connection.customHeaders, decoded.connection.customHeaders)
        assertEquals(connection.anthropicVersion, decoded.connection.anthropicVersion)
        assertEquals(model.contextWindow, decoded.models.single().contextWindow)
        assertEquals(model.extraBodyJson, decoded.models.single().extraBodyJson)
        assertEquals(model.parsedExtraBody(), decoded.snapshot(decoded.models.single()).request().extraBody)

        val root = Json.parseToJsonElement(encoded.toString(Charsets.UTF_8)).jsonObject
        assertEquals(3, root.getValue("version").jsonPrimitive.int)
        val oldProvider = root.getValue("providers").jsonArray.single().jsonObject.toMutableMap()
        listOf("headers", "anthropicVersion", "enabled").forEach { oldProvider.remove(it) }
        oldProvider["models"] = JsonArray(oldProvider.getValue("models").jsonArray.map {
            JsonObject(it.jsonObject - setOf("contextWindow", "extraBody"))
        })
        val legacy = JsonObject(root + ("providers" to JsonArray(listOf(JsonObject(oldProvider)))))
        val old = ProviderConnectionsCodec.decode(legacy.toString().toByteArray()).providers.single()
        assertTrue(old.connection.enabled); assertTrue(old.connection.customHeaders.isEmpty())
        assertNull(old.connection.anthropicVersion); assertNull(old.models.single().contextWindow)
        assertNull(old.models.single().extraBodyJson); assertTrue(old.settings(old.models.single()).extraBody.isEmpty())
    }

    @Test fun invalidModelOptionsFailBeforeSaving() {
        listOf(1_023, 10_000_001).forEach {
            assertThrows(IllegalArgumentException::class.java) { EnabledModel("m", contextWindow = it) }
        }
        listOf("[]", "null", "{broken", " ".repeat(16_385)).forEach {
            assertThrows(IllegalArgumentException::class.java) { EnabledModel("m", extraBodyJson = it) }
        }
        assertTrue(EnabledModel("m", extraBodyJson = "  " ).parsedExtraBody().isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            ProviderConnection("p", "P", "https://example.invalid", customHeaders = mapOf("Authorization" to "secret"))
        }
    }

    @Test fun allTemplateProtocolsPreserveModelMetadata() {
        listOf("openai-chat", "openai-responses", "anthropic", "gemini").forEach { protocol ->
            val raw = """{"id":"p","name":"P","protocol":"$protocol","baseUrl":"https://example.invalid/v1","models":[{"id":"m","displayName":"Model","contextWindow":128000,"maxOutputTokens":2048,"reasoningLevels":["low","high"],"defaultReasoningLevel":"low"}]}"""
            val template = parseProviderTemplate("pack", "Pack", "1", "providers/p.json", raw.toByteArray())
            val model = anthropicTemplateModel(template, "m")
            assertEquals("Model", model.alias); assertEquals(128_000, model.contextWindow)
            assertEquals(2048, model.parameters.maxOutputTokens); assertEquals("low", model.parameters.reasoningLevel)
            assertEquals(listOf("low", "high"), model.reasoningLevels)
        }
    }

    private fun snapshot(vision: Boolean = true) = OpenAiRunSnapshot(OpenAiProviderSettings("p",
        "https://example.invalid/v1", "m", parameters = OpenAiParameters(maxOutputTokens = 4096),
        compat = OpenAiChatConfig.Compat(supportsImageInput = vision)), ApiKeyCredentials("test-key"))

    @Test fun screenVisionUsesTheCurrentRunAndExpiresWithItsBinding() {
        val models = RunModelSnapshots()
        assertFalse(models.supportsScreenImages("a"))
        models.bind("a", snapshot(true))
        models.bind("b", snapshot(false))
        assertTrue(models.supportsScreenImages("a"))
        assertFalse(models.supportsScreenImages("b"))
        models.bind("a", snapshot(false))
        assertFalse(models.supportsScreenImages("a"))
        models.bind("b", snapshot(true))
        models.release("b")
        assertFalse(models.supportsScreenImages("b"))
    }

    private fun response(tool: Boolean = false): String = if (tool)
        """data: {"id":"probe","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_probe","type":"function","function":{"name":"probe_ping","arguments":"{}"}}]},"finish_reason":null}]}""" + "\n\n" +
        """data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""" + "\n\ndata: [DONE]\n\n"
    else """data: {"id":"probe","choices":[{"index":0,"delta":{"content":"OK"},"finish_reason":null}]}""" + "\n\n" +
        """data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""" + "\n\ndata: [DONE]\n\n"

    @Test fun probePassesAllCapabilitiesWithTinyRequests() = runBlocking {
        val requests = mutableListOf<JsonObject>()
        val result = ModelCapabilityProbe.probe(snapshot()) { ModelTransport { _, body, _ -> flow {
            val request = Json.parseToJsonElement(body).jsonObject
            requests += request
            emit(TransportEvent.Headers(200, "text/event-stream", null))
            emit(TransportEvent.Bytes(response(tool = requests.size == 2).toByteArray()))
        } } }
        assertEquals(ProbeStatus.PASS, result.text); assertEquals(ProbeStatus.PASS, result.tools)
        assertEquals(ProbeStatus.PASS, result.vision); assertNull(result.errorMessage)
        assertTrue(result.latencyMs >= 0); assertEquals(3, requests.size)
        requests.forEach { assertEquals(32, it.getValue("max_completion_tokens").jsonPrimitive.int) }
        val parts = requests.last().getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray
        val url = parts.last().jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content
        val bytes = java.util.Base64.getDecoder().decode(url.substringAfter(','))
        assertEquals(67, bytes.size)
        assertEquals(1, java.nio.ByteBuffer.wrap(bytes, 16, 4).int)
        assertEquals(1, java.nio.ByteBuffer.wrap(bytes, 20, 4).int)
    }

    @Test fun probeFailsTextAndSkipsRemainingStepsWithoutLeakingErrors() = runBlocking {
        var calls = 0
        val result = ModelCapabilityProbe.probe(snapshot()) { ModelTransport { _, _, _ -> flow {
            calls++
            throw IllegalStateException("https://secret.invalid test-key")
        } } }
        assertEquals(1, calls); assertEquals(ProbeStatus.FAIL, result.text)
        assertEquals(ProbeStatus.SKIPPED, result.tools); assertEquals(ProbeStatus.SKIPPED, result.vision)
        assertNotNull(result.errorMessage); assertFalse(result.errorMessage!!.contains("secret"))
        assertFalse(result.errorMessage.orEmpty().contains("test-key")); assertFalse(result.errorMessage.orEmpty().contains("https"))
    }

    @Test fun probeRequiresTextAndCompletedToolCallsAndSkipsDisabledVision() = runBlocking {
        var calls = 0
        val result = ModelCapabilityProbe.probe(snapshot(vision = false)) { ModelTransport { _, _, _ -> flow {
            calls++
            emit(TransportEvent.Headers(200, "text/event-stream", null))
            emit(TransportEvent.Bytes(response().toByteArray()))
        } } }
        assertEquals(2, calls); assertEquals(ProbeStatus.PASS, result.text)
        assertEquals(ProbeStatus.FAIL, result.tools); assertEquals(ProbeStatus.SKIPPED, result.vision)
        val empty = ModelCapabilityProbe.probe(snapshot()) { ModelTransport { _, _, _ -> flow {
            emit(TransportEvent.Headers(200, "text/event-stream", null))
            emit(TransportEvent.Bytes("data: [DONE]\n\n".toByteArray()))
        } } }
        assertEquals(ProbeStatus.FAIL, empty.text)
    }

    @Test fun probeRejectsHttpErrorsAndPropagatesCancellation() = runBlocking {
        var calls = 0
        val result = ModelCapabilityProbe.probe(snapshot()) { ModelTransport { _, _, _ -> flow {
            calls++
            emit(TransportEvent.Headers(if (calls == 3) 401 else 200, "text/event-stream", null))
            emit(TransportEvent.Bytes(if (calls == 3) "secret test-key".toByteArray() else response(calls == 2).toByteArray()))
        } } }
        assertEquals(ProbeStatus.PASS, result.text); assertEquals(ProbeStatus.PASS, result.tools)
        assertEquals(ProbeStatus.FAIL, result.vision); assertFalse(result.errorMessage.orEmpty().contains("test-key"))
        // An adapter-local cancellation in an active caller is deliberately a model failure.
        val internalFailure = ModelCapabilityProbe.probe(snapshot()) {
            ModelTransport { _, _, _ -> flow { throw CancellationException() } }
        }
        assertEquals(ProbeStatus.FAIL, internalFailure.text)
        val started = CompletableDeferred<Unit>()
        var returned = false
        val job = launch {
            ModelCapabilityProbe.probe(snapshot()) { ModelTransport { _, _, _ -> flow {
                started.complete(Unit)
                awaitCancellation()
            } } }
            returned = true
        }
        withTimeout(5_000) { started.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertFalse(returned)
    }

    @Test fun probeCredentialsRespectDraftNoAuthAndSavedEndpointWithoutChangingStorage() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = OpenAiSettingsStore(temp.newFolder(), AesGcmSecretCipher("probe-test") { key })
        val connection = ProviderConnection("p", "Provider", "https://example.invalid/v1")
        val model = EnabledModel("m")
        store.saveProvider(connection, listOf(model), "saved-key")
        val revision = store.revision.value
        assertEquals("saved-key", store.snapshotForModelProbe(connection, model, "", "p").target().credentials.accessToken())
        val changed = connection.copy(baseUrl = "https://other.invalid/v1")
        assertEquals("draft-key", store.snapshotForModelProbe(changed, model, "draft-key", "p").target().credentials.accessToken())
        assertEquals("", store.snapshotForModelProbe(connection.copy(noAuth = true), model, "", null).target().credentials.accessToken())
        val error = assertThrows(ProviderSettingsException::class.java) { store.snapshotForModelProbe(changed, model, "", "p") }
        assertEquals(ProviderSettingsException.Failure.ENDPOINT_CHANGED, error.failure)
        assertEquals(revision, store.revision.value); assertEquals(listOf("saved-key"), store.exportSecrets())
    }
}
