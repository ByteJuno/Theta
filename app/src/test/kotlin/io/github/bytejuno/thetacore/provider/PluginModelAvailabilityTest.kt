package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.sdk.protocol.*
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PluginModelAvailabilityTest {
    private val previous = OpenAiRunSnapshot(
        OpenAiProviderSettings("previous", "https://example.invalid/v1", "other"), NoAuthCredentials)
    private val previousRef = ModelRef("previous", "other")
    private val base = ProviderCatalog(
        listOf(ConfiguredProvider(ProviderConnection("previous", "Previous", "https://example.invalid/v1", noAuth = true),
            listOf(EnabledModel("other")))), ModelBindings(activeChatModelRef = previousRef))

    private fun provider(models: () -> List<ModelInfo> = { listOf(modelInfo("chosen")) }) =
        BoundModelProvider("io.example.local", object : ModelProvider {
            override val id = "local"
            override val displayName = "Local"
            override suspend fun listModels(auth: Credentials) = models()
            override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow { }
        })

    @Test fun disablingSelectedProviderRequiresExplicitModelChange(): Unit = runBlocking {
        val bound = provider()
        val source = AtomicReference(listOf(bound))
        val selection = MemoryPluginModelSelectionStore()
        val registry = PluginModelProviderRegistry({ source.get() }, selection)
        registry.refresh()
        val selected = ModelRef(bound.providerId, "chosen")
        registry.selectPluginModel(selected)
        source.set(emptyList())
        registry.refresh()
        assertUnavailable(registry, selected)
        assertEquals(selected, selection.read())
        registry.selectPluginModel(null)
        assertSame(previous, registry.snapshotForActiveChat { previous })
        assertEquals(previousRef, registry.mergeCatalog(base).bindings.activeChatModelRef)
    }

    @Test fun coldStartWaitsForSelectedProviderMetadataAndResumesSameModel(): Unit = runBlocking {
        val bound = provider()
        val selected = ModelRef(bound.providerId, "chosen")
        val selection = MemoryPluginModelSelectionStore().apply { write(selected) }
        val registry = PluginModelProviderRegistry({ listOf(bound) }, selection)
        assertUnavailable(registry, selected)
        registry.refresh()
        val resolved = registry.snapshotForActiveChat { error("Unexpected model switch") }
        assertEquals(selected.providerId, resolved.settings.providerId)
        assertEquals(selected.modelId, resolved.settings.model)
        assertNotNull(registry.mergeCatalog(base).model(selected))
    }

    @Test fun removedModelDoesNotSwitchToAnotherModelOrPreviousProvider(): Unit = runBlocking {
        val models = AtomicReference(listOf(modelInfo("chosen"), modelInfo("replacement")))
        val bound = provider { models.get() }
        val registry = PluginModelProviderRegistry({ listOf(bound) })
        registry.refresh()
        val selected = ModelRef(bound.providerId, "chosen")
        registry.selectPluginModel(selected)
        models.set(listOf(modelInfo("replacement")))
        registry.refresh()
        assertUnavailable(registry, selected)
        val replacement = ModelRef(bound.providerId, "replacement")
        registry.selectPluginModel(replacement)
        assertEquals("replacement", registry.snapshotForActiveChat { error("Unexpected fallback") }.settings.model)
    }

    private fun assertUnavailable(registry: PluginModelProviderRegistry, selected: ModelRef) {
        var calledFallback = false
        val failure = runCatching { registry.snapshotForActiveChat { calledFallback = true; previous } }.exceptionOrNull()
        assertTrue(failure.toString(), failure is ProviderSettingsException)
        assertEquals(ProviderSettingsException.Failure.NOT_CONFIGURED, (failure as ProviderSettingsException).failure)
        assertFalse(calledFallback)
        assertEquals(selected, registry.selectedPluginModel.value)
        val catalog = registry.mergeCatalog(base)
        assertEquals(selected, catalog.bindings.activeChatModelRef)
        assertNull(catalog.model(catalog.bindings.activeChatModelRef))
    }
}
