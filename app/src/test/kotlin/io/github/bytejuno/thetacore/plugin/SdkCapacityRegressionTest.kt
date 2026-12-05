package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.protocol.*
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SdkCapacityRegressionTest {
    @Test fun childrenWaitForNormalCapacityAndEachExecuteOnce() = childrenAtCapacity(false)
    @Test fun waitingChildCanCancelWithoutReleasingOtherWorkers() = childrenAtCapacity(true)

    private fun childrenAtCapacity(cancelWaiting: Boolean): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-capacity").toFile()
        val budget = PluginExecutionBudget() // Keep production's two slots per plugin.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val release = CompletableDeferred<Unit>()
        val entered = AtomicInteger()
        val counts = ConcurrentHashMap<String, AtomicInteger>()
        try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
            val service = HostToolBridgeRoot(budget).initialize(policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store }
            val tool = object : Tool {
                override val id = "held"
                override val spec = ToolSpec(id, "held tool", buildJsonObject {
                    put("type", "object"); putJsonObject("properties") { }
                }, risk = ToolRisk.READ, parallelSafe = true)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                    counts.computeIfAbsent(env.sessionId) { AtomicInteger() }.incrementAndGet()
                    entered.incrementAndGet()
                    // Logical cancellation never proves this worker has exited.
                    withContext(NonCancellable) { release.await() }
                    return ToolResult("done", effect = ToolEffect.NONE)
                }
            }
            service.catalog.registerPlugin("io.example.capacity", "1", tool, tool.id)
            val provider = object : ModelProvider {
                override val id = "model"; override val displayName = id
                override suspend fun listModels(auth: Credentials) = listOf(modelInfo("m"))
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow {
                    started("response", "m")
                    if (request.messages.none { it.role == Role.TOOL }) {
                        toolCallStart(0, "wire", request.tools.single().name)
                        toolCallDelta(0, "{}"); partEnd(0); finished(FinishReason.TOOL_CALLS)
                    } else { textDelta(0, "done"); partEnd(0); finished(FinishReason.STOP) }
                }
            }
            val registry = PluginModelProviderRegistry({ listOf(BoundModelProvider("io.example.model", provider)) }, scope = scope)
            registry.refresh()
            registry.selectPluginModel(ModelRef(registry.providers.value.single().connection.providerId, "m"))
            val bridge = HostSessionBridge({ service }, HostBlobStore({ service }),
                { _, _ -> registry.snapshotForActiveChat { error("missing") } },
                { snapshot, reader -> snapshot.target(mediaReader = reader) })
            fun launchChild(prompt: String) = async { bridge.runSubagent(subagentTask(prompt) {
                allowedTools = setOf("io.example.capacity/held")
            }) }
            val first = launchChild("first"); val second = launchChild("second")
            await { entered.get() == 2 }
            val third = launchChild("third")
            await { store.records().size == 3 && store.records().any { it.state == Status.READY } }
            assertFalse(third.isCompleted)
            assertEquals(2, entered.get())
            if (cancelWaiting) {
                withTimeout(5000) { third.cancelAndJoin() }
                val cancelled = store.records().single { it.state == Status.CANCELLED }
                assertNull(cancelled.instance)
                assertEquals(2, budget.occupiedSlots())
                first.cancel()
                await { store.records().any { it.state == Status.CANCELLED && it.instance?.state == InstanceState.UNCONFIRMED } }
                // The cancelled running tool still owns its slot until its real body exits.
                assertEquals(2, budget.occupiedSlots())
                assertEquals(2, entered.get())
            }
            release.complete(Unit)
            if (cancelWaiting) first.join() else assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { first.await() }.status)
            assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { second.await() }.status)
            if (!cancelWaiting) assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { third.await() }.status)
            await { budget.occupiedSlots() == 0 }
            assertEquals(if (cancelWaiting) 2 else 3, entered.get())
            assertTrue(counts.values.all { it.get() == 1 })
            assertTrue(store.records().all { it.instance == null || it.instance!!.state == InstanceState.EXIT_CONFIRMED })
        } } finally { release.complete(Unit); scope.cancel(); budget.close(); root.deleteRecursively() }
    }

    @Test fun templateCapacityRetryHonorsDisableAndReplacement(): Unit = runBlocking {
        for (mode in listOf("retry", "disable", "replace")) {
            val root = Files.createTempDirectory("sdk-template-capacity").toFile()
            val budget = PluginExecutionBudget(perPluginSlots = 1)
            val scheduler = TestCoroutineScheduler()
            val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
            val errors = mutableListOf<Throwable>()
            try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                val catalog = FrozenToolCatalog(DefinitionGate(), budget, owner,
                    io.github.bytejuno.thetacore.agent.execution.Schema202012Validator())
                val lease = requireNotNull(budget.reserve("io.example.template", owner, {}, {}))
                val bridge = PluginSubagentBridge({ error("not executed") }, owner, { _, _, error -> errors += error })
                val token = Any()
                fun template(label: String) = object : SubagentTemplate {
                    override val id = "worker"; override val displayName = label
                    override val description = label; override val systemPrompt = label
                }
                bridge.attachCatalog(catalog)
                bridge.attachPlugin("io.example.template", "1", token)
                bridge.onRegistrationsChanged("io.example.template", token,
                    listOf(RegisteredExtension("worker", template("old"), 1)), false)
                bridge.activatePlugin("io.example.template", token)
                scheduler.runCurrent()
                assertFalse(catalog.registeredDefinitions().any { it.toolKey == "subagent/worker" })
                assertTrue(errors.toString(), errors.isEmpty())
                when (mode) {
                    "disable" -> bridge.deactivatePlugin("io.example.template", token)
                    "replace" -> bridge.onRegistrationsChanged("io.example.template", token,
                        listOf(RegisteredExtension("worker", template("new"), 2)), false)
                }
                scheduler.runCurrent()
                lease.abandon()
                if (mode == "disable") {
                    scheduler.advanceUntilIdle()
                    assertFalse(catalog.registeredDefinitions().any { it.toolKey == "subagent/worker" })
                } else {
                    await { scheduler.runCurrent(); catalog.registeredDefinitions().any { it.toolKey == "subagent/worker" } }
                    val installed = catalog.registeredDefinitions().single { it.toolKey == "subagent/worker" }
                    assertTrue(installed.description.contains(if (mode == "replace") "new" else "old"))
                }
                assertTrue(errors.toString(), errors.isEmpty())
                bridge.deactivatePlugin("io.example.template", token)
                scheduler.runCurrent()
            } } finally { owner.cancel(); budget.close(); root.deleteRecursively() }
        }
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(10000) {
        while (!condition()) delay(5)
    }
}
