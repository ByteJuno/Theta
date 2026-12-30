package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.gemini.VertexEndpoint
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.transport.*
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class ModelRouteTest {
    @get:Rule val temp = TemporaryFolder()
    private val connection = ProviderConnection("hub", "Hub", "https://example.invalid/v1")
    private val standard = EnabledModel("standard")
    private val routed = EnabledModel("second", protocolOverride = "openai-responses", baseUrlOverride = "https://example.invalid/alternate/v1")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmSecretCipher("routes-test") { key }

    @Test fun mixedCatalogSupportsProtocolShapeAndOnlyUsesOverridesForNewConnections() {
        val provider = communityProviders("""{"proxy":{"npm":"@ai-sdk/openai-compatible","api":"https://example.invalid/v1",
            "models":{"standard":{},"second":{"provider":{"api":"https://example.invalid/alternate/v1/","npm":"@ai-sdk/openai"}},
                "native":{"provider":{"npm":"@ai-sdk/anthropic"}},"google":{"provider":{"npm":"@ai-sdk/google"}},
                "shape":{"provider":{"shape":"responses"}},"chat":{"provider":{"shape":"completions","npm":"@ai-sdk/openai"}}}}}""").single()
        val ids = provider.models.keys.toList()
        val models = provider.addTo(emptyList(), ids, null, newConnection = true)
        assertEquals(listOf("openai-chat", "openai-responses", "anthropic", "gemini", "openai-responses", "openai-chat"),
            models.map { it.protocolFor(connection) })
        assertEquals(routed.baseUrlOverride, models[1].baseUrlOverride)
        val append = provider.addTo(listOf(standard), ids, null)
        assertSame(standard, append.first())
        assertTrue(append.all { it.protocolOverride == null && it.baseUrlOverride == null })
    }

    @Test fun invalidOrUnsupportedCatalogRoutesAreExcludedWithoutChangingTheirProtocol() {
        val models = communityProviders("""{"hub":{"npm":"@ai-sdk/openai-compatible","api":"https://example.invalid/v1",
            "models":{"valid":{},"unknown":{"provider":{"npm":"unrecognized"}},
                "wrong":{"provider":{"api":"https://elsewhere.invalid/v1"}},"shape":{"provider":{"shape":"vendor-only"}},
                "credentials":{"provider":{"api":"https://a:b@example.invalid/v1"}},
                "changedPort":{"provider":{"api":"https://example.invalid:444/v1"}},
                "query":{"provider":{"api":"https://example.invalid/fast?value=2"}},
                "downgrade":{"provider":{"api":"http://example.invalid/fast"}},
                "malformed":{"provider":{"api":false}},"null":{"provider":null}}}}""").single().models
        assertEquals(setOf("valid"), models.keys)
    }

    @Test fun oneConnectionPreservesSeparateRoutesAfterReloadAndSendsTheCorrectWireRequest() = runBlocking {
        val dir = temp.newFolder()
        val store = OpenAiSettingsStore(dir, cipher)
        val catalog = store.saveProvider(connection, listOf(standard, routed), "synthetic-key")
        val choice = catalog.choices(ModelPurpose.CHAT, "").single { it.ref.modelId == "second" }
        assertEquals("openai-responses", choice.protocol)
        assertEquals(routed.baseUrlOverride, choice.baseUrl)
        val cold = OpenAiSettingsStore(dir, cipher)
        val restored = cold.readProviderCatalog().providers.single().models
        assertEquals(2, restored.size)
        for ((expected, actual) in listOf(standard, routed).zip(restored)) {
            // OpenAiParameters has reference equality. Compare every parameter and the rest of the model separately.
            assertEquals(expected.copy(parameters = actual.parameters), actual)
            with(actual.parameters) {
                assertEquals(expected.parameters.maxOutputTokens, maxOutputTokens)
                assertEquals(expected.parameters.temperature, temperature)
                assertEquals(expected.parameters.topP, topP)
                assertEquals(expected.parameters.reasoningLevel, reasoningLevel)
                assertEquals(expected.parameters.parallelToolCalls, parallelToolCalls)
                assertEquals(expected.parameters.stopSequences, stopSequences)
            }
        }
        val normal = cold.snapshotForNewRun()
        assertEquals("openai-chat", normal.protocol)
        assertEquals(connection.baseUrl, normal.settings.baseUrl)
        cold.selectChatModel(choice.ref)
        val selected = cold.snapshotForNewRun()
        assertEquals("openai-responses", selected.protocol)
        var endpoint = ""
        var body = ""
        val transport = ModelTransport { url, json, _ -> flow {
            endpoint = url
            body = json
            emit(TransportEvent.Headers(401, "application/json", null))
            emit(TransportEvent.Bytes("{}".toByteArray()))
        } }
        selected.target(transport).provider.chat(selected.request(), selected.target().credentials).toList()
        assertEquals("https://example.invalid/alternate/v1/responses", endpoint)
        assertTrue("input" in Json.parseToJsonElement(body).jsonObject)
        assertEquals("openai-chat", normal.protocol)
        cold.saveProvider(connection, listOf(standard, routed.copy(alias = "renamed")), "")
        assertEquals(selected.settings.baseUrl, cold.snapshotForNewRun().settings.baseUrl)
    }

    @Test fun editedAddressCannotReuseExistingKeyForProbeOrSave() {
        val store = OpenAiSettingsStore(temp.newFolder(), cipher)
        store.saveProvider(connection, listOf(standard, routed), "synthetic-key")
        for (other in listOf(routed.copy(baseUrlOverride = "https://example.invalid/next"), routed.copy(modelId = "new"))) {
            assertThrows(ProviderSettingsException::class.java) {
                store.snapshotForModelProbe(connection, other, "", connection.providerId)
            }
            assertThrows(ProviderSettingsException::class.java) {
                store.saveProvider(connection, listOf(standard, other), "")
            }
        }
        val unchanged = store.snapshotForModelProbe(connection, routed, "", connection.providerId)
        assertEquals(routed.baseUrlOverride, unchanged.settings.baseUrl)
        assertEquals("openai-responses", unchanged.protocol)
        val other = routed.copy(baseUrlOverride = "https://example.invalid/next")
        store.saveProvider(connection, listOf(standard, other), "new-synthetic-key")
        assertEquals(other.baseUrlOverride, store.readProviderCatalog().model(ModelRef("hub", "second"))?.baseUrlOverride)
    }

    @Test fun nativeRoutesSurviveReloadWithoutChangingProviderDefaultsOrVertexAuthentication() {
        val root = temp.newFolder()
        val store = OpenAiSettingsStore(root, cipher)
        val gemini = EnabledModel("google", image = true, protocolOverride = "gemini", baseUrlOverride = "https://example.invalid/v1beta")
        val claude = EnabledModel("claude", protocolOverride = "anthropic")
        store.saveProvider(connection, listOf(standard, gemini, claude), "synthetic-key")
        val cold = OpenAiSettingsStore(root, cipher)
        for (model in listOf(gemini, claude, standard)) {
            cold.selectChatModel(ModelRef("hub", model.modelId))
            val run = cold.snapshotForNewRun()
            assertEquals(model.protocolFor(connection), run.protocol)
            assertEquals(model.endpointFor(connection), run.settings.baseUrl)
            assertEquals("openai-chat", cold.readProviderCatalog().providers.single().connection.protocol)
        }
        for (vertex in listOf(VertexEndpoint(), VertexEndpoint("test-id", "eu"))) {
            val project = connection.copy(baseUrl = vertex.baseUrl, protocol = "gemini")
            assertThrows(IllegalArgumentException::class.java) {
                store.saveProvider(project, listOf(claude), "synthetic-key")
            }
            assertFalse(modelEndpointAllowed(vertex.baseUrl, vertex.baseUrl + "//"))
        }
    }

    @Test fun switchingToNativeProtocolFiltersStaleEffortAndPreservesDisabledLevels() {
        val origin = standard.copy(reasoningLevels = listOf("minimal", "low", "max"),
            parameters = OpenAiParameters(maxOutputTokens = 1234, reasoningLevel = "max"))
        val gemini = origin.forProtocolChange("gemini")
        assertEquals(listOf("minimal", "low"), gemini.reasoningLevels)
        assertNull(gemini.parameters.reasoningLevel)
        assertEquals(1234, gemini.parameters.maxOutputTokens)
        val anthropic = origin.forProtocolChange("anthropic")
        assertEquals(listOf("low", "max"), anthropic.reasoningLevels)
        assertEquals("max", anthropic.parameters.reasoningLevel)
        assertNull(origin.forProtocolChange("gemini", listOf("max")).reasoningLevels)
        assertEquals(emptyList<String>(), origin.forProtocolChange("gemini", emptyList()).reasoningLevels)
        assertNull(origin.forProtocolChange("anthropic", emptyList()).parameters.reasoningLevel)
    }

    @Test fun invalidManualAddressAndUnsupportedCombinationsFailBeforePersistence() {
        val store = OpenAiSettingsStore(temp.newFolder(), cipher)
        for (url in listOf("https://example.invalid:444/v1", "https://example.invalid/v1#x", "http://example.invalid/v1",
            "https:example.invalid/v1", "https:///example.invalid/v1", "https://@example.invalid/v1",
            "https://unrelated.invalid/v1", "https://name@example.invalid/v2", "https://example.invalid?q=x", "/relative")) {
            assertThrows(IllegalArgumentException::class.java) {
                store.saveProvider(connection, listOf(routed.copy(baseUrlOverride = url)), "synthetic-key")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.saveProvider(connection.copy(noAuth = true), listOf(routed.copy(protocolOverride = "gemini")), "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.saveProvider(connection, listOf(routed.copy(protocolOverride = "anthropic", image = true)), "synthetic-key")
        }
        assertThrows(IllegalArgumentException::class.java) { routed.copy(protocolOverride = "plugin") }
        assertTrue(store.readProviderCatalog().providers.isEmpty())
    }
}
