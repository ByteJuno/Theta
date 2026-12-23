package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.chatRequest
import io.github.bytejuno.thetacore.agent.run.RunIdentity
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.protocol.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SdkCallbackBoundaryTest {
    @Test fun blockedProviderReplayAllowsRunCancellationBeforeStreamStarts(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val chats = AtomicInteger()
        val pool = PluginWorkerPool(1, "replay-cancel-test")
        val caller = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val raw = object : ModelProvider by provider({ chats.incrementAndGet() }) {
            override fun canReplay(data: ReplayData, targetModel: String): Boolean {
                entered.complete(Unit); release.await(); return true
            }
        }
        try { withService { service, _ ->
            val store = service.sessionStore!!
            store.createHistory("replay-session").use { history -> history.append(0, replayHistory()) }
            store.openHistory("replay-session").use { history ->
                val task = launch(caller) {
                    io.github.bytejuno.thetacore.agent.run.AgentRunLoop(
                        RunIdentity("chain", "replay-session", "run"),
                        io.github.bytejuno.thetacore.agent.run.ModelTarget("plugin",
                            SdkModelProviderBridge(PLUGIN, raw, callbackPool = pool),
                            io.github.bytejuno.thetacore.agent.protocol.Credentials { "" }),
                        chatRequest("m"), history,
                        io.github.bytejuno.thetacore.agent.run.LedgerToolExecutor(
                            service.ledger, service.catalog.gate, emptyList(), service.runBridge()),
                    ).run()
                }
                try {
                    withTimeout(5000) { entered.await() }
                    task.cancel()
                    assertTrue("Cancellation must not wait for replay compatibility",
                        withTimeoutOrNull(1500) { task.join(); true } == true)
                    assertEquals(0, chats.get())
                    pool.close()
                    assertFalse("Cancelled callback retains its worker until actual return", pool.awaitTermination(50))
                } finally { release.countDown(); task.cancelAndJoin() }
            }
        } } finally { release.countDown(); caller.close(); pool.close(); assertTrue(pool.awaitTermination(5000)) }
    }

    @Test fun providerReplayTimeoutRetainsWorkerAndRejectsLateCompatibility(): Unit = runBlocking {
        val pool = PluginWorkerPool(1, "replay-timeout-test")
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val raw = object : ModelProvider by provider({}) {
            override fun canReplay(data: ReplayData, targetModel: String): Boolean {
                calls.incrementAndGet(); entered.complete(Unit); release.await(); return true
            }
        }
        val bridge = SdkModelProviderBridge(PLUGIN, raw, callbackPool = pool, callbackTimeoutMillis = 150)
        try {
            val first = async { bridge.resolveReplayCompatibility(replayHistory(), "m") }
            withTimeout(5000) { entered.await() }
            assertFalse(withTimeout(1500) { first.await() })
            assertFalse(withTimeout(1500) { bridge.resolveReplayCompatibility(replayHistory(), "m") })
            assertEquals(1, calls.get())
            release.countDown()
            pool.close()
            assertTrue(pool.awaitTermination(5000))
            assertFalse("A late true result must not approve the rejected request", first.await())
        } finally { release.countDown(); pool.close(); assertTrue(pool.awaitTermination(5000)) }
    }

    private fun replayHistory() = listOf(
        io.github.bytejuno.thetacore.agent.protocol.message(io.github.bytejuno.thetacore.agent.protocol.Role.USER,
            io.github.bytejuno.thetacore.agent.protocol.textPart("first")),
        io.github.bytejuno.thetacore.agent.protocol.message(io.github.bytejuno.thetacore.agent.protocol.Role.ASSISTANT,
            io.github.bytejuno.thetacore.agent.protocol.textPart("prior reply",
                io.github.bytejuno.thetacore.agent.protocol.replayData("custom", "m", "state"))),
        io.github.bytejuno.thetacore.agent.protocol.message(io.github.bytejuno.thetacore.agent.protocol.Role.USER,
            io.github.bytejuno.thetacore.agent.protocol.textPart("continue")),
    )

    @Test fun returnedPatchGetterTimesOutAndHealthyHookContinues(): Unit = runBlocking {
        val entered = CompletableDeferred<Thread>()
        val release = CountDownLatch(1)
        val healthyCalls = AtomicInteger()
        val errors = mutableListOf<String>()
        val caller = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val blocked = object : AgentHook {
            override val id = "blocked"
            override val priority = 2
            override suspend fun beforeModelRequest(ctx: ModelRequestHookContext): ModelRequestPatch =
                object : ModelRequestPatch by (modelRequestPatch { system = "late" }) {
                    override val system: String get() {
                        entered.complete(Thread.currentThread())
                        release.await()
                        return "late"
                    }
                }
        }
        val healthy = object : AgentHook {
            override val id = "healthy"
            override suspend fun beforeModelRequest(ctx: ModelRequestHookContext): ModelRequestPatch {
                healthyCalls.incrementAndGet()
                return modelRequestPatch { system = "healthy" }
            }
        }
        val hooks = HostAgentHookRegistry({ listOf(BoundAgentHook("p", blocked), BoundAgentHook("q", healthy)) },
            timeoutMillis = 150, onHookError = { _, id, _ -> errors += id })
        val task = async(caller) { hooks.beforeModelRequest(IDENTITY, 0, chatRequest("m")) }
        try {
            withTimeout(5000) { entered.await() }
            // Four callback budgets, matching the original failure observation.
            val result = withTimeoutOrNull(1500) { task.await() }
            assertNotNull("Returned interface getters must remain inside the callback deadline", result)
            assertEquals("healthy", result!!.system)
            assertEquals(1, healthyCalls.get())
            assertEquals(listOf("blocked"), errors)
        } finally { release.countDown(); task.cancelAndJoin(); caller.close() }
    }

    @Test fun throwingPriorityIsIsolatedAndHealthyHookContinues(): Unit = runBlocking {
        val healthyCalls = AtomicInteger()
        val errors = mutableListOf<Throwable>()
        val bad = object : AgentHook {
            override val id = "bad"
            override val priority: Int get() = error("broken priority")
        }
        val good = object : AgentHook {
            override val id = "good"
            override suspend fun beforeModelRequest(ctx: ModelRequestHookContext): ModelRequestPatch? {
                healthyCalls.incrementAndGet(); return null
            }
        }
        val hooks = HostAgentHookRegistry({ listOf(BoundAgentHook("a", bad), BoundAgentHook("b", good)) },
            onHookError = { _, _, error -> errors += error })
        hooks.beforeModelRequest(IDENTITY, 0, chatRequest("m"))
        assertEquals(1, healthyCalls.get())
        assertEquals("broken priority", errors.single().message)
    }

    @Test fun blockedMetadataAllowsParentCancellation(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val hook = object : AgentHook {
            override val id = "blocked"
            override val priority: Int get() { entered.complete(Unit); release.await(); return 0 }
            override suspend fun beforeModelRequest(ctx: ModelRequestHookContext): ModelRequestPatch? {
                calls.incrementAndGet(); return null
            }
        }
        val registry = HostAgentHookRegistry({ listOf(BoundAgentHook("p", hook, "registered")) })
        val task = launch(Dispatchers.Default) { registry.beforeModelRequest(IDENTITY, 0, chatRequest("m")) }
        try {
            withTimeout(5000) { entered.await() }
            task.cancel()
            assertTrue(withTimeoutOrNull(1500) { task.join(); true } == true)
            assertEquals(0, calls.get())
        } finally { release.countDown(); task.cancelAndJoin() }
    }

    @Test fun nestedToolDecisionGetterTimesOutWithoutSkippingHealthyHook(): Unit = runBlocking {
        val release = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        val bad = object : AgentHook {
            override val id = "bad"
            override val priority = 1
            override suspend fun beforeToolCall(ctx: ToolCallHookContext): ToolCallDecision =
                object : ToolCallDecision.ShortCircuit {
                    override val result: ToolResult get() {
                        entered.complete(Unit); release.await(); return ToolResult("late")
                    }
                }
        }
        val good = object : AgentHook {
            override val id = "good"
            override suspend fun beforeToolCall(ctx: ToolCallHookContext) = ToolCallDecision.shortCircuit(ToolResult("healthy"))
        }
        val hooks = HostAgentHookRegistry({ listOf(BoundAgentHook("p", bad), BoundAgentHook("q", good)) }, timeoutMillis = 250)
        try {
            val result = withTimeout(5000) { hooks.beforeToolCall(IDENTITY, "call", "tool", "tool", "{}") }
            assertTrue(entered.isCompleted)
            assertEquals("healthy", (result as io.github.bytejuno.thetacore.agent.run.ToolHookDecision.ShortCircuit).result.text)
        } finally { release.countDown() }
    }

    @Test fun providerModeTimeoutRetainsWorkerCapacityAndRejectsLateResult(): Unit = runBlocking {
        val pool = PluginWorkerPool(1, "mode-test")
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val raw = object : ModelProvider by provider({}) {
            override fun executionMode(request: ChatRequest): ModelExecutionMode {
                calls.incrementAndGet(); entered.complete(Unit); release.await()
                return ModelExecutionMode.GENERATION_ONLY
            }
        }
        val bridge = SdkModelProviderBridge(PLUGIN, raw, callbackPool = pool, callbackTimeoutMillis = 150)
        try {
            val first = async { runCatching { bridge.resolveExecutionMode(chatRequest("m")) } }
            withTimeout(5000) { entered.await() }
            assertEquals("Provider execution mode timed out", withTimeout(1500) { first.await() }.exceptionOrNull()?.message)
            val second = runCatching { bridge.resolveExecutionMode(chatRequest("m")) }
            assertTrue(second.exceptionOrNull() is java.util.concurrent.RejectedExecutionException)
            assertEquals(1, calls.get())
            release.countDown()
            pool.close()
            assertTrue(pool.awaitTermination(5000))
            assertTrue(first.await().isFailure)
        } finally { release.countDown(); pool.close(); pool.awaitTermination(5000) }
    }

    @Test fun registeredTemplateRemainsFrozenForLookupAndRunDefaults(): Unit = runBlocking {
        val changed = AtomicBoolean(false)
        val readsAfterRegistration = AtomicInteger()
        val tools = linkedSetOf<String>()
        val raw = object : SubagentTemplate {
            private fun <T> read(value: T): T {
                if (changed.get()) { readsAfterRegistration.incrementAndGet(); error("late template getter") }
                return value
            }
            override val id get() = read("worker")
            override val displayName get() = read("Worker")
            override val description get() = read("Description")
            override val systemPrompt get() = read("Frozen role")
            override val preferredProviderId get() = read("provider")
            override val preferredModelId get() = read("m")
            override val allowedTools get() = read(tools)
            override val reasoningLevel get() = read("low")
            override val maxSteps get() = read(2)
        }
        withService { service, budget ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val registrations = PluginSubagentBridge({ error("not dispatched") }, scope)
            val token = Any()
            registrations.attachCatalog(service.catalog)
            registrations.attachPlugin(PLUGIN, "1", token)
            registrations.onRegistrationsChanged(PLUGIN, token, listOf(RegisteredExtension("worker", raw, 1)), false)
            registrations.activatePlugin(PLUGIN, token)
            try {
                withTimeout(5000) { while (registrations.activeTemplates().isEmpty() || budget.occupiedSlots() != 0) delay(5) }
                changed.set(true)
                tools += "host/clock"
                val frozen = registrations.activeTemplates().single().template
                assertNotSame(raw, frozen)
                assertEquals("Frozen role", frozen.systemPrompt)
                assertEquals(emptySet<String>(), frozen.allowedTools)
                val seen = CompletableDeferred<ChatRequest>()
                val provider = provider { request -> seen.complete(request) }
                val bound = BoundModelProvider(PLUGIN, provider)
                val registry = PluginModelProviderRegistry({ listOf(bound) })
                registry.refresh()
                val snapshot = requireNotNull(registry.snapshotForModel(ModelRef(bound.providerId, "m")))
                val bridge = HostSessionBridge({ service }, HostBlobStore({ service }), { providerId, modelId ->
                    assertEquals("provider", providerId); assertEquals("m", modelId); snapshot
                }, { selected, reader -> selected.target(mediaReader = reader) },
                    templateLookup = { id -> registrations.activeTemplates().singleOrNull { it.id == id }?.template })
                val result = withTimeout(5000) { bridge.runSubagent(subagentTask("work") { templateId = "worker" }) }
                assertEquals(SubagentStatus.COMPLETED, result.status)
                assertEquals("Frozen role", seen.await().system)
                assertEquals("low", seen.await().reasoningLevel)
                assertTrue(seen.await().tools.isEmpty())
                assertEquals(0, readsAfterRegistration.get())
            } finally { registrations.deactivatePlugin(PLUGIN, token); scope.cancel() }
            assertTrue(registrations.activeTemplates().isEmpty())
        }
    }

    @Test fun blockedProviderModeAllowsRunCancellationBeforeStreamStarts(): Unit = runBlocking {
        val entered = CompletableDeferred<Thread>()
        val release = CountDownLatch(1)
        val chats = AtomicInteger()
        val caller = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val provider = object : ModelProvider by provider({ chats.incrementAndGet() }) {
            override fun executionMode(request: ChatRequest): ModelExecutionMode {
                entered.complete(Thread.currentThread()); release.await()
                return ModelExecutionMode.GENERATION_ONLY
            }
        }
        try { withService { service, _ ->
            val bound = BoundModelProvider(PLUGIN, provider)
            val registry = PluginModelProviderRegistry({ listOf(bound) })
            registry.refresh()
            val snapshot = requireNotNull(registry.snapshotForModel(ModelRef(bound.providerId, "m")))
            val bridge = HostSessionBridge({ service }, HostBlobStore({ service }), { _, _ -> snapshot },
                { selected, reader -> selected.target(mediaReader = reader) })
            val task = launch(caller) { bridge.runSubagent(subagentTask("work") { allowedTools = emptySet() }) }
            try {
                withTimeout(5000) { entered.await() }
                task.cancel()
                assertTrue("Cancellation must not wait for the provider getter", withTimeoutOrNull(1500) { task.join(); true } == true)
                assertEquals(0, chats.get())
                service.sessionStore!!.sessionPreviews().forEach { service.sessionStore!!.createHistory(it.sessionId).close() }
            } finally { release.countDown(); task.cancelAndJoin() }
        } } finally { release.countDown(); caller.close() }
    }

    private fun provider(onChat: (ChatRequest) -> Unit) = object : ModelProvider {
        override val id = "provider"
        override val displayName = "Provider"
        override suspend fun listModels(auth: Credentials) = listOf(modelInfo("m"))
        override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
        override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow {
            onChat(request)
            started("response", "m"); textDelta(0, "done"); partEnd(0); finished(FinishReason.STOP)
        }
    }

    private suspend fun withService(action: suspend (HostToolExecutionService, PluginExecutionBudget) -> Unit) {
        val root = Files.createTempDirectory("sdk-callback-boundary").toFile()
        val budget = PluginExecutionBudget(processSlots = 1)
        try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
            action(HostToolBridgeRoot(budget).initialize { store }, budget)
            withTimeout(5000) { while (budget.occupiedSlots() != 0) delay(5) }
        } } finally { budget.close(); root.deleteRecursively() }
    }

    companion object {
        private const val PLUGIN = "io.example.boundary"
        private val IDENTITY = RunIdentity("chain", "session", "run")
    }
}
