package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.sdk.protocol.*
import io.github.bytejuno.thetacore.plugin.PluginWorkerPool
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PluginProviderMetadataTest {
    @Test fun nonCooperativeGetterTimesOutWithoutReleasingItsWorkerAndHealthyProviderLoads(): Unit = runBlocking {
        val pool = PluginWorkerPool(2, "metadata-test")
        val release = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        val errors = CopyOnWriteArrayList<String>()
        val blocked = BoundModelProvider("io.example.blocked", provider(name = {
            entered.complete(Unit); release.await(); "Late"
        }))
        val good = BoundModelProvider("io.example.good", provider())
        val registry = PluginModelProviderRegistry({ listOf(blocked, good) },
            onProviderError = { plugin, _, _ -> errors += plugin }, metadataPool = pool, metadataTimeoutMillis = 300)
        try {
            withTimeout(5000) { registry.refresh() }
            assertTrue(entered.isCompleted)
            assertEquals(listOf(blocked.pluginId), errors)
            assertEquals(listOf(good.providerId), registry.providers.value.map { it.connection.providerId })
            assertNull(registry.snapshotForModel(ModelRef(blocked.providerId, "model")))
            pool.close()
            assertFalse("Timed-out getter still owns its worker", pool.awaitTermination(100))
        } finally {
            release.countDown(); pool.close()
            assertTrue(pool.awaitTermination(5000))
        }
        assertEquals(listOf(good.providerId), registry.providers.value.map { it.connection.providerId })
    }

    @Test fun callerCancellationStopsRefreshWithoutPublishingLateMetadata(): Unit = runBlocking {
        val pool = PluginWorkerPool(1, "metadata-cancel-test")
        val release = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        val bound = BoundModelProvider("io.example.cancel", provider(name = {
            entered.complete(Unit); release.await(); "Late"
        }))
        val registry = PluginModelProviderRegistry({ listOf(bound) }, metadataPool = pool)
        val refresh = launch { registry.refresh() }
        try {
            withTimeout(5000) { entered.await() }
            withTimeout(1000) { refresh.cancelAndJoin() }
            pool.close()
            assertFalse(pool.awaitTermination(100))
            assertTrue(registry.providers.value.isEmpty())
        } finally {
            release.countDown(); refresh.cancelAndJoin(); pool.close()
            assertTrue(pool.awaitTermination(5000))
        }
        assertTrue(registry.providers.value.isEmpty())
    }

    @Test fun blockedGetterDoesNotBlockMainOrRevocationAndLateResultStaysRevoked(): Unit = runBlocking {
        val release = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        val block = AtomicBoolean(false)
        val callerThread = AtomicReference<Thread>()
        val getterThread = AtomicReference<Thread>()
        val provider = provider(name = {
            if (block.get()) {
                getterThread.set(Thread.currentThread())
                entered.complete(Unit)
                release.await()
            }
            "Provider"
        })
        val bound = BoundModelProvider("io.example.blocked", provider)
        val active = AtomicReference(listOf(bound))
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + main)
        val registry = PluginModelProviderRegistry({ active.get() }, scope = scope)
        val ref = ModelRef(bound.providerId, "model")
        try {
            registry.refresh()
            block.set(true)
            withContext(main) { callerThread.set(Thread.currentThread()); registry.refreshAsync() }
            withTimeout(5000) { entered.await() }
            active.set(emptyList())
            val revoked = async(Dispatchers.Default) { registry.refreshAsync() }
            assertTrue("Revocation must finish before the getter returns",
                withTimeoutOrNull(1000) { revoked.await(); true } == true)
            assertTrue("Main must remain responsive", withTimeoutOrNull(1000) { withContext(main) { true } } == true)
            assertNotSame(callerThread.get(), getterThread.get())
            assertTrue(registry.providers.value.isEmpty())
            assertNull(registry.snapshotForModel(ref))
            release.countDown()
            withTimeout(5000) { scope.coroutineContext[Job]!!.children.toList().joinAll() }
            assertTrue(registry.providers.value.isEmpty())
            assertNull(registry.snapshotForModel(ref))
        } finally {
            release.countDown()
            scope.cancel()
            withTimeout(5000) { scope.coroutineContext[Job]!!.join() }
            main.close()
        }
    }

    @Test fun metadataFailuresAreIsolatedAndCatalogMatchesSnapshots(): Unit = runBlocking {
        val errors = CopyOnWriteArrayList<String>()
        val good = BoundModelProvider("io.example.good", provider())
        val throwingName = BoundModelProvider("io.example.name", provider(name = { error("name getter") }))
        val throwingModel = BoundModelProvider("io.example.model", provider(models = {
            listOf(object : ModelInfo by modelInfo("model") {
                override val inputKinds: Set<MediaKind>? get() = error("model getter")
            })
        }))
        val invalid = BoundModelProvider("io.example.invalid", provider(models = {
            listOf(object : ModelInfo by modelInfo("model") { override val id = "" })
        }))
        val registry = PluginModelProviderRegistry({ listOf(throwingName, throwingModel, invalid, good) },
            onProviderError = { plugin, _, _ -> errors += plugin })
        registry.refresh()
        assertEquals(setOf(throwingName.pluginId, throwingModel.pluginId, invalid.pluginId), errors.toSet())
        assertEquals(listOf(good.providerId), registry.providers.value.map { it.connection.providerId })
        for (bound in listOf(throwingName, throwingModel, invalid, good)) {
            assertEquals(bound === good, registry.snapshotForModel(ModelRef(bound.providerId, "model")) != null)
        }
    }

    @Test fun publishedMetadataIsDeeplyFrozenAndReadPathsNeverReenterPlugin(): Unit = runBlocking {
        val rejectReads = AtomicBoolean(false)
        fun checkRead() { check(!rejectReads.get()) { "Plugin metadata read after publication" } }
        val levels = mutableListOf("low", "high")
        val input = mutableSetOf(MediaKind.IMAGE)
        val output = mutableSetOf(MediaKind.IMAGE)
        val support = object : ToolSupport by toolSupport() {
            override val mediaInResults: Boolean get() { checkRead(); return true }
        }
        val info = object : ModelInfo by modelInfo("model") {
            override val id: String get() { checkRead(); return "model" }
            override val displayName: String get() { checkRead(); return "Original" }
            override val reasoningLevels: List<String> get() { checkRead(); return levels }
            override val defaultReasoningLevel = "low"
            override val maxOutputTokens = 1234
            override val inputKinds: Set<MediaKind> get() { checkRead(); return input }
            override val outputKinds: Set<MediaKind> get() { checkRead(); return output }
            override val tools: ToolSupport get() { checkRead(); return support }
        }
        val models = mutableListOf(info)
        val provider = object : ModelProvider {
            override val id: String get() { checkRead(); return "provider" }
            override val displayName: String get() { checkRead(); return "Original provider" }
            override suspend fun listModels(auth: Credentials) = models
            override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow { }
        }
        val bound = BoundModelProvider("io.example.frozen", provider)
        val active = AtomicReference(listOf(bound))
        val registry = PluginModelProviderRegistry({ active.get() })
        registry.refresh()
        rejectReads.set(true)
        levels.clear(); input.clear(); output.clear(); models.clear()
        val ref = ModelRef(bound.providerId, "model")
        registry.selectPluginModel(ref)
        val catalog = registry.mergeCatalog(ProviderCatalog())
        assertEquals("Original provider", catalog.providers.single().connection.displayName)
        assertEquals(listOf("low", "high"), catalog.providers.single().models.single().reasoningLevels)
        val snapshot = requireNotNull(registry.snapshotForModel(ref))
        assertEquals(1234, snapshot.settings.parameters.maxOutputTokens)
        assertEquals("low", snapshot.settings.parameters.reasoningLevel)
        val route = requireNotNull(QuickModelChoice(effort = "high").catalog(catalog).quickRoute())
        assertEquals("high", route.reasoning)
        val quick = requireNotNull(registry.snapshotForQuickRun(route))
        assertEquals("high", quick.settings.parameters.reasoningLevel)
        assertEquals(1234, quick.settings.parameters.maxOutputTokens)
        val protocolDefault = requireNotNull(QuickModelChoice(effort = null).catalog(catalog).quickRoute())
        assertNull(requireNotNull(registry.snapshotForQuickRun(protocolDefault)).settings.parameters.reasoningLevel)
        assertEquals("low", requireNotNull(registry.snapshotForModel(ref)).settings.parameters.reasoningLevel)
        val bridge = snapshot.target().provider
        assertTrue(bridge.contextConfigurationKey().contains("provider"))
        assertTrue(bridge.supportsMediaInput(io.github.bytejuno.thetacore.agent.protocol.MediaKind.IMAGE, "model"))
        assertTrue(bridge.supportsToolResultMedia(io.github.bytejuno.thetacore.agent.protocol.MediaKind.IMAGE, "model"))
        active.set(emptyList())
        registry.refresh()
        assertFalse(registry.isPluginProvider(bound.providerId))
        assertNull(registry.snapshotForQuickRun(route))
        assertNull(registry.snapshotForModel(ref))
    }

    private fun provider(name: () -> String = { "Provider" }, models: () -> List<ModelInfo> = { listOf(modelInfo("model")) }) =
        object : ModelProvider {
            override val id = "provider"
            override val displayName: String get() = name()
            override suspend fun listModels(auth: Credentials) = models()
            override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow { }
        }
}
