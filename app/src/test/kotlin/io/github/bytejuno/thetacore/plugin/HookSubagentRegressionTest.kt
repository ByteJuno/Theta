package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.ToolCallAncestry
import io.github.bytejuno.thetacore.sdk.*
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class HookSubagentRegressionTest {
    @Test fun beforeHookChildPausesForAncestorResource() = hookChild(after = false, conflict = true)
    @Test fun afterHookChildPausesForAncestorResource() = hookChild(after = true, conflict = true)
    @Test fun beforeHookChildCompletesAtExecutionCapacity() = hookChild(after = false, conflict = false)
    @Test fun afterHookChildCompletesAtExecutionCapacity() = hookChild(after = true, conflict = false)

    private fun hookChild(after: Boolean, conflict: Boolean): Unit = runBlocking {
        lateinit var bridge: HostSessionBridge
        val errors = ConcurrentLinkedQueue<Throwable>()
        val results = ConcurrentLinkedQueue<SubagentRunResult>()
        val sawAncestor = CompletableDeferred<Boolean>()
        val leaves = AtomicInteger()
        val parents = AtomicInteger()
        val hook = object : AgentHook {
            override val id = "delegate"
            private suspend fun delegate(callId: String) {
                sawAncestor.complete(currentCoroutineContext()[ToolCallAncestry]?.contains(callId) == true)
                results.add(bridge.runSubagent(task("leaf")))
            }
            override suspend fun beforeToolCall(ctx: ToolCallHookContext): ToolCallDecision {
                if (!after && ctx.toolKey == "$PLUGIN/parent") delegate(ctx.callId)
                return ToolCallDecision.Proceed
            }
            override suspend fun afterToolCall(ctx: ToolResultHookContext): ToolResult? {
                if (after && ctx.toolKey == "$PLUGIN/parent") delegate(ctx.callId)
                return null
            }
        }
        val hooks = HostAgentHookRegistry({ listOf(BoundAgentHook(PLUGIN, hook)) },
            onHookError = { _, _, error -> errors.add(error) })
        withService(hooks) { service, budget ->
            bridge = bridge(service)
            val leaf = tool("leaf", if (conflict) "screen" else null) { leaves.incrementAndGet() }
            val parent = tool("parent", if (conflict) "screen" else null) { parents.incrementAndGet() }
            listOf(parent, leaf).forEach { service.catalog.registerPlugin(PLUGIN, "1", it, it.id) }
            val result = withTimeout(10000) { bridge.runSubagent(task("parent")) }
            assertEquals(SubagentStatus.COMPLETED, result.status)
            assertTrue("Hook must inherit the host call ancestry", sawAncestor.await())
            assertTrue(errors.toString(), errors.isEmpty())
            val child = results.single()
            assertEquals(if (conflict) SubagentStatus.PAUSED else SubagentStatus.COMPLETED, child.status)
            if (conflict) assertTrue(child.reason, child.reason.contains("ancestor", ignoreCase = true))
            assertEquals(if (conflict) 0 else 1, leaves.get())
            assertEquals(1, parents.get())
            await { budget.occupiedSlots() == 0 }
            assertTrue(service.sessionStore!!.records().all {
                it.instance == null || it.instance!!.state == InstanceState.EXIT_CONFIRMED
            })
        }
    }

    @Test fun cancelledHookChildRetainsActualExitAndParentAdmission() = heldChild(cancelParent = true)
    @Test fun timedOutHookChildRetainsActualExitAndParentAdmission() = heldChild(cancelParent = false)

    private fun heldChild(cancelParent: Boolean): Unit = runBlocking {
        lateinit var bridge: HostSessionBridge
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val childRunClosed = CompletableDeferred<Unit>()
        val hookError = CompletableDeferred<Throwable>()
        val parentCalls = AtomicInteger()
        val hooks = HostAgentHookRegistry({ listOf(BoundAgentHook(PLUGIN, object : AgentHook {
            override val id = "held-child"
            override suspend fun beforeToolCall(ctx: ToolCallHookContext): ToolCallDecision {
                if (ctx.toolKey == "$PLUGIN/parent") {
                    try { bridge.runSubagent(task("leaf")) }
                    finally { childRunClosed.complete(Unit) }
                }
                return ToolCallDecision.Proceed
            }
        })) }, onHookError = { _, _, error -> hookError.complete(error) })
        withService(hooks) { service, budget ->
            bridge = bridge(service)
            val leaf = tool("leaf", "screen") {
                entered.complete(Unit)
                withContext(NonCancellable) { release.await() }
            }
            val parent = tool("parent") { parentCalls.incrementAndGet() }
            listOf(parent, leaf).forEach { service.catalog.registerPlugin(PLUGIN, "1", it, it.id) }
            val run = async { bridge.runSubagent(task("parent")) }
            try {
                withTimeout(10000) { entered.await() }
                if (cancelParent) withTimeout(10000) { run.cancelAndJoin() }
                val store = service.sessionStore!!
                await { store.records().any { it.input.definition?.toolKey == "$PLUGIN/leaf" && it.state == Status.CANCELLED } }
                assertEquals(0, parentCalls.get())
                assertEquals(2, budget.occupiedSlots())
                assertTrue(store.records().all { it.instance?.state == InstanceState.UNCONFIRMED })
                // A timeout/cancellation cannot admit the parent's tool body while this
                // non-cooperative child still owns the sole execution slot and resource.
                release.complete(Unit)
                if (!cancelParent) {
                    assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { run.await() }.status)
                    assertEquals("Agent hook timed out", hookError.await().message)
                }
                await { budget.occupiedSlots() == 0 && store.records().all { it.instance?.state == InstanceState.EXIT_CONFIRMED } }
                assertEquals(if (cancelParent) 0 else 1, parentCalls.get())
            } finally {
                release.complete(Unit)
                run.cancelAndJoin()
                await { budget.occupiedSlots() == 0 }
                // Tool workers exit before the isolated hook unwinds its child run's
                // journal/history. Do not close SQLite while that owner is still active.
                if (entered.isCompleted) withTimeout(10000) { childRunClosed.await() }
            }
            service.sessionStore!!.sessionPreviews().forEach { session ->
                service.sessionStore!!.createHistory(session.sessionId).close()
            }
        }
    }

    private fun bridge(service: HostToolExecutionService): HostSessionBridge {
        val provider = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow {
                emit(Events.started("r", "m"))
                if (request.messages.none { it.role == Role.TOOL }) {
                    emit(Events.toolStart(0, "wire", request.tools.single().name))
                    emit(Events.toolDelta(0, "{}")); emit(Events.end(0)); emit(Events.finished(FinishReason.TOOL_CALLS))
                } else { emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP)) }
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("local", "http://localhost/v1", "m"),
            NoAuthCredentials, protocol = "plugin", customProvider = { provider })
        return HostSessionBridge({ service }, HostBlobStore({ service }), { _, _ -> snapshot },
            { selected, reader -> selected.target(mediaReader = reader) })
    }

    private fun task(id: String) = subagentTask(id) { allowedTools = setOf("$PLUGIN/$id") }
    private fun tool(id: String, resource: String? = null, action: suspend () -> Unit) = object : Tool {
        override val id = id
        override val spec = ToolSpec(id, id, buildJsonObject { put("type", "object") },
            risk = ToolRisk.READ, parallelSafe = true, exclusiveResource = resource)
        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            action(); return ToolResult(id, effect = ToolEffect.NONE)
        }
    }

    private suspend fun withService(hooks: HostAgentHookRegistry,
        block: suspend (HostToolExecutionService, PluginExecutionBudget) -> Unit) {
        val root = Files.createTempDirectory("hook-child").toFile()
        val budget = PluginExecutionBudget(processSlots = 1, perPluginSlots = 1)
        try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
            block(HostToolBridgeRoot(budget).initialize(agentHooks = hooks,
                policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store }, budget)
        } } finally { budget.close(); root.deleteRecursively() }
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(10000) { while (!condition()) delay(5) }
    private companion object { const val PLUGIN = "io.example.hookchild" }
}
