package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.SubagentTemplate
import io.github.bytejuno.thetacore.sdk.protocol.*
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SdkRegistrationLifecycleTest {
    @Test fun sameNameTemplatesRejectCollisionAndOldOwnerCannotRevokeReplacement(): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-template-owner").toFile()
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
            val service = HostToolBridgeRoot(budget).initialize { store }
            val errors = CopyOnWriteArrayList<Pair<String, Throwable>>()
            val bridge = PluginSubagentBridge({ error("not executed") }, scope,
                { plugin, _, error -> errors += plugin to error })
            bridge.attachCatalog(service.catalog)
            val a = Any(); val b = Any(); val replacement = Any()
            fun register(plugin: String, token: Any, registration: Long, name: String) {
                bridge.onRegistrationsChanged(plugin, token,
                    listOf(RegisteredExtension("worker", template(name), registration)), false)
                bridge.activatePlugin(plugin, token)
            }
            fun current() = service.catalog.registeredDefinitions().singleOrNull { it.toolKey == "subagent/worker" }
            bridge.attachPlugin("io.example.a", "1", a)
            register("io.example.a", a, 1, "A")
            await { current()?.owner == "io.example.a" }
            val original = current()
            bridge.attachPlugin("io.example.b", "1", b)
            register("io.example.b", b, 1, "B")
            await { errors.isNotEmpty() || current()?.owner == "io.example.b" }
            assertEquals("First registration must keep the global template id", original, current())
            assertEquals(listOf("io.example.b"), errors.map { it.first })
            assertEquals(listOf("io.example.a"), bridge.activeTemplates().map { it.pluginId })
            bridge.deactivatePlugin("io.example.b", b)
            assertEquals(original, current())

            // A new context can reuse its own ID after the old registration is revoked.
            bridge.attachPlugin("io.example.a", "2", replacement)
            register("io.example.a", replacement, 1, "A replacement")
            await { current()?.version == "2" }
            bridge.deactivatePlugin("io.example.a", a)
            assertEquals("2", current()?.version)
            assertEquals("A replacement", bridge.activeTemplates().single().template.displayName)
            bridge.onRegistrationsChanged("io.example.a", replacement,
                listOf(RegisteredExtension("worker", template("A next"), 2)), false)
            await { current()?.description?.startsWith("A next:") == true }
            bridge.deactivatePlugin("io.example.a", replacement)
            assertNull(current())

            // The rejected plugin may explicitly register again once the ID is free.
            bridge.attachPlugin("io.example.b", "2", b)
            register("io.example.b", b, 2, "B retry")
            await { current()?.owner == "io.example.b" }
            bridge.deactivatePlugin("io.example.a", replacement)
            assertEquals("io.example.b", current()?.owner)
            bridge.deactivatePlugin("io.example.b", b)
            assertNull(current())
        } } finally { scope.cancel(); budget.close(); root.deleteRecursively() }
    }

    @Test fun lateTemplateMetadataCannotReplaceNewOwner(): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-template-late").toFile()
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
            val service = HostToolBridgeRoot(budget).initialize { store }
            val bridge = PluginSubagentBridge({ error("not executed") }, scope)
            bridge.attachCatalog(service.catalog)
            val a = Any(); val b = Any()
            val slow = object : SubagentTemplate {
                override val id = "worker"
                override val displayName: String get() { entered.complete(Unit); release.await(); return "Old" }
                override val description = "old"
                override val systemPrompt = "old"
            }
            bridge.attachPlugin("io.example.a", "1", a)
            bridge.onRegistrationsChanged("io.example.a", a, listOf(RegisteredExtension("worker", slow, 1)), false)
            bridge.activatePlugin("io.example.a", a)
            withTimeout(5000) { entered.await() }
            bridge.deactivatePlugin("io.example.a", a)
            bridge.attachPlugin("io.example.b", "1", b)
            bridge.onRegistrationsChanged("io.example.b", b, listOf(RegisteredExtension("worker", template("B"), 1)), false)
            bridge.activatePlugin("io.example.b", b)
            await { service.catalog.registeredDefinitions().any { it.toolKey == "subagent/worker" && it.owner == "io.example.b" } }
            release.countDown()
            scope.coroutineContext[Job]!!.children.toList().joinAll()
            assertEquals("io.example.b", service.catalog.registeredDefinitions().single { it.toolKey == "subagent/worker" }.owner)
            assertEquals(listOf("io.example.b"), bridge.activeTemplates().map { it.pluginId })
            bridge.deactivatePlugin("io.example.a", a)
            assertTrue(service.catalog.registeredDefinitions().any { it.toolKey == "subagent/worker" })
        } } finally { release.countDown(); scope.cancel(); budget.close(); root.deleteRecursively() }
    }

    @Test fun providerRevocationPrecedesBlockedRefreshAndLateResultsStayRevoked(): Unit = runBlocking {
        val release = CompletableDeferred<Unit>(); val entered = CompletableDeferred<Unit>()
        var block = false
        val a = BoundModelProvider("io.example.a", provider("a"))
        val b = BoundModelProvider("io.example.b", provider("b") {
            if (block) { entered.complete(Unit); release.await() }
        })
        val active = AtomicReference(listOf(a, b))
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        val registry = PluginModelProviderRegistry({ active.get() }, scope = scope)
        val ref = ModelRef(a.providerId, "model")
        try {
            registry.refresh(); registry.selectPluginModel(ref)
            block = true
            val old = async { registry.refresh() }
            withTimeout(5000) { entered.await() }
            active.set(listOf(b))
            registry.refreshAsync() // Do not dispatch this job: revocation must already be visible.
            assertFalse(registry.providers.value.any { it.connection.providerId == a.providerId })
            assertNull(registry.snapshotForModel(ref))
            assertFalse(registry.isPluginProvider(a.providerId))
            assertFalse(registry.mergeCatalog(ProviderCatalog()).providers.any { it.connection.providerId == a.providerId })
            var fallback = false
            assertThrows(ProviderSettingsException::class.java) {
                registry.snapshotForActiveChat { fallback = true; error("fallback") }
            }
            assertFalse(fallback)
            assertEquals(ref, registry.mergeCatalog(ProviderCatalog()).bindings.activeChatModelRef)
            assertThrows(ProviderSettingsException::class.java) { registry.selectPluginModel(ref) }
            release.complete(Unit); old.await()
            await {
                scheduler.runCurrent()
                scope.coroutineContext[Job]!!.children.none { it.isActive }
            }
            assertEquals(listOf(b.providerId), registry.providers.value.map { it.connection.providerId })
            assertNull(registry.snapshotForModel(ref))
        } finally { release.complete(Unit); scope.cancel() }
    }

    private fun template(name: String) = object : SubagentTemplate {
        override val id = "worker"; override val displayName = name
        override val description = name; override val systemPrompt = name
    }
    @Test fun reRegisteredProviderObjectRequiresFreshModelList(): Unit = runBlocking {
        val release = CompletableDeferred<Unit>(); val entered = CompletableDeferred<Unit>()
        var block = false
        val provider = provider("same") { if (block) { entered.complete(Unit); release.await() } }
        val owner = Any()
        val first = BoundModelProvider("io.example.p", provider, owner, 1)
        val second = BoundModelProvider("io.example.p", provider, owner, 2)
        val source = AtomicReference(listOf(first))
        val registry = PluginModelProviderRegistry({ source.get() })
        registry.refresh()
        val ref = ModelRef(first.providerId, "model")
        assertNotNull(registry.snapshotForModel(ref))
        block = true
        val old = async { registry.refresh() }
        try {
            withTimeout(5000) { entered.await() }
            source.set(listOf(second))
            assertNull(registry.snapshotForModel(ref))
            assertTrue(registry.providers.value.isEmpty())
            release.complete(Unit); old.await()
            assertNull(registry.snapshotForModel(ref))
            registry.refresh()
            assertNotNull(registry.snapshotForModel(ref))
        } finally { release.complete(Unit); old.cancelAndJoin() }
    }
    private fun provider(id: String, load: suspend () -> Unit = {}) = object : ModelProvider {
        override val id = id; override val displayName = id
        override suspend fun listModels(auth: Credentials): List<ModelInfo> { load(); return listOf(modelInfo("model")) }
        override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow { }
    }
    private suspend fun await(condition: () -> Boolean) = withTimeout(5000) { while (!condition()) delay(5) }
}
