package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.agent.ledger.ApprovalPolicy
import io.github.bytejuno.thetacore.chat.ImageAttachments
import io.github.bytejuno.thetacore.plugin.tools.HostImageGenerationTool
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.protocol.*
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubagentModelSelectionTest {
    @get:Rule val temp = TemporaryFolder()
    private fun settings() = OpenAiSettingsStore(temp.newFolder(), AesGcmSecretCipher("child-models") {
        key
    })
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun provider() = object : ModelProvider {
        override val id = "models"
        override val displayName = id
        override suspend fun listModels(auth: Credentials) = listOf(modelInfo("default"), modelInfo("requested"))
        override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
        override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow {
            started("r", request.model)
            if (request.messages.none { it.role == Role.TOOL }) {
                toolCallStart(0, "wire", request.tools.single().name)
                toolCallDelta(0, "{\"prompt\":\"draw\"}"); partEnd(0); finished(FinishReason.TOOL_CALLS)
            } else { textDelta(0, "done"); partEnd(0); finished(FinishReason.STOP) }
        }
    }
    private fun save(store: OpenAiSettingsStore, id: String, models: List<EnabledModel>) = store.saveProvider(
        ProviderConnection(id, id, "http://localhost/v1", noAuth = true), models, "")

    @Test fun singleFieldOverridesResolveCatalogIdentityAndInvalidCombinationsFail(): Unit = runBlocking {
        val store = settings()
        save(store, "saved", listOf(EnabledModel("default", runtimeProviderId = "adapter"), EnabledModel("requested")))
        save(store, "other", listOf(EnabledModel("default")))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val registry = PluginModelProviderRegistry({ emptyList() }, scope = scope)
        // Keep the registration identity stable across source calls.
        val bound = BoundModelProvider("io.example.models", provider())
        val plugins = PluginModelProviderRegistry({ listOf(bound) }, scope = scope)
        try {
            assertEquals("requested", resolveModelSnapshot(null, "requested", registry, store).settings.model)
            assertEquals("saved", resolveModelSnapshot(null, "requested", registry, store).settings.providerId)
            assertEquals("other", resolveModelSnapshot("other", null, registry, store).settings.providerId)
            assertThrows(ProviderSettingsException::class.java) { resolveModelSnapshot(null, "missing", registry, store) }
            assertThrows(ProviderSettingsException::class.java) { resolveModelSnapshot("missing", null, registry, store) }
            plugins.refresh(); plugins.selectPluginModel(ModelRef(bound.providerId, "default"))
            assertEquals("requested", resolveModelSnapshot(null, "requested", plugins, store).settings.model)
            assertEquals(bound.providerId, resolveModelSnapshot(null, "requested", plugins, store).settings.providerId)
            assertEquals("other", resolveModelSnapshot("other", null, plugins, store).settings.providerId)
            assertThrows(ProviderSettingsException::class.java) { resolveModelSnapshot(bound.providerId, "missing", plugins, store) }
            assertEquals(ModelRef(bound.providerId, "default"), plugins.selectedPluginModel.value)
            assertEquals(ModelRef("saved", "default"), store.readProviderCatalog().bindings.activeChatModelRef)
        } finally { scope.cancel() }
    }

    @Test fun pluginDefaultAndExplicitChildUseIndependentImagesAndReleaseTheirBindings(): Unit = runBlocking {
        val store = settings()
        // Image-only catalog: plugin chat must not require a static chat model or its credentials.
        save(store, "images", listOf(EnabledModel("paint", chat = false, image = true), EnabledModel("new-paint", chat = false, image = true)))
        store.selectImageModel(ModelRef("images", "paint"))
        val bound = BoundModelProvider("io.example.models", provider())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val registry = PluginModelProviderRegistry({ listOf(bound) }, scope = scope)
        val budget = PluginExecutionBudget()
        val generated = AtomicInteger()
        try {
            registry.refresh(); registry.selectPluginModel(ModelRef(bound.providerId, "default"))
            val selected = resolveModelSnapshot(null, null, registry, store)
            val explicit = resolveModelSnapshot(bound.providerId, "requested", registry, store)
            assertEquals("paint", selected.imageSnapshot!!.settings.model)
            assertEquals("paint", explicit.imageSnapshot!!.settings.model)
            store.selectImageModel(ModelRef("images", "new-paint"))
            assertEquals("paint", selected.imageSnapshot!!.settings.model)
            assertEquals("new-paint", resolveModelSnapshot(null, null, registry, store).imageSnapshot!!.settings.model)
            store.selectImageModel(ModelRef("images", "paint"))
            AndroidAgentStore.open(temp.newFolder(), BundledSQLiteDriver()).use { db ->
                var imageTool: HostImageGenerationTool? = null
                val service = HostToolBridgeRoot(budget).initialize(
                    policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }),
                    imageTool = {
                        HostImageGenerationTool(ImageAttachments(db.privateImages), { snapshot, _ ->
                            assertEquals("paint", snapshot.settings.model)
                            generated.incrementAndGet(); byteArrayOf(1, 2, 3)
                        }, { it }).also { imageTool = it }
                    },
                ) { db }
                val bridge = HostSessionBridge({ service }, HostBlobStore({ service }),
                    { p, m -> resolveModelSnapshot(p, m, registry, store) }, { snapshot, reader -> snapshot.target(mediaReader = reader) })
                for (explicitSelection in listOf(false, true)) {
                    val result = bridge.runSubagent(subagentTask("draw") {
                        if (explicitSelection) { providerId = bound.providerId; modelId = "requested" }
                        allowedTools = setOf("host/generate_image")
                    })
                    assertEquals(SubagentStatus.COMPLETED, result.status)
                    withTimeout(10000) {
                        while (runCatching { imageTool!!.configurations.image(result.runId) }.isSuccess) delay(5)
                    }
                }
                assertEquals(2, generated.get())
            }
            store.selectImageModel(null)
            assertNull(resolveModelSnapshot(null, null, registry, store).imageSnapshot)
        } finally { budget.close(); scope.cancel() }
    }
}
