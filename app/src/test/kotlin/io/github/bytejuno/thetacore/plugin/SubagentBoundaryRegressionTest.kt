package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.AgentRunHooks
import io.github.bytejuno.thetacore.chat.ImageAttachments
import io.github.bytejuno.thetacore.plugin.tools.HostImageGenerationTool
import io.github.bytejuno.thetacore.sdk.*
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SubagentBoundaryRegressionTest {
    @Test fun childPausesInsteadOfWaitingForParentResource() = ancestorConflict(false)
    @Test fun grandchildPausesInsteadOfWaitingForAncestorResource() = ancestorConflict(true)

    private fun ancestorConflict(nested: Boolean): Unit = runBlocking {
        withService { service, budget, _ ->
            val bridge = bridge(service)
            val paused = CompletableDeferred<SubagentRunResult>()
            val releaseParent = CompletableDeferred<Unit>()
            val leafCalls = AtomicInteger()
            val leaf = tool("leaf", "screen") { leafCalls.incrementAndGet(); ToolResult("leaf", effect = ToolEffect.NONE) }
            val middle = tool("middle") {
                paused.complete(bridge.runSubagent(task("leaf")))
                ToolResult("middle", effect = ToolEffect.NONE)
            }
            val parent = tool("parent", "screen") {
                try {
                    val result = bridge.runSubagent(task(if (nested) "middle" else "leaf"))
                    if (!nested) paused.complete(result)
                    withContext(NonCancellable) { releaseParent.await() }
                    ToolResult("parent", effect = ToolEffect.NONE)
                } finally { withContext(NonCancellable) { releaseParent.await() } }
            }
            listOf(parent, middle, leaf).forEach { service.catalog.registerPlugin(PLUGIN, "1", it, it.id) }
            val run = async { bridge.runSubagent(task("parent")) }
            var independent: Deferred<SubagentRunResult>? = null
            try {
                val result = withTimeout(10000) { paused.await() }
                assertEquals(SubagentStatus.PAUSED, result.status)
                assertTrue(result.reason, result.reason.contains("ancestor", ignoreCase = true))
                assertEquals(0, leafCalls.get())
                val owner = service.sessionStore!!.records().single { it.input.definition?.toolKey == "$PLUGIN/parent" }
                assertEquals(Status.RUNNING, owner.state)
                assertEquals(InstanceState.UNCONFIRMED, owner.instance!!.state)
                assertNull(service.sessionStore.records().single { it.input.definition?.toolKey == "$PLUGIN/leaf" }.instance)
                // An independent run must still queue, rather than inheriting another run's ancestry.
                independent = async { bridge.runSubagent(task("leaf")) }
                await { service.sessionStore.records().count { it.input.definition?.toolKey == "$PLUGIN/leaf" } == 2 }
                assertFalse(independent.isCompleted)
                assertEquals(0, leafCalls.get())
                releaseParent.complete(Unit)
                assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { run.await() }.status)
                assertEquals(SubagentStatus.COMPLETED, withTimeout(10000) { independent.await() }.status)
                assertEquals(1, leafCalls.get())
                await { budget.occupiedSlots() == 0 }
                assertTrue(service.sessionStore.records().all { it.instance == null || it.instance!!.state == InstanceState.EXIT_CONFIRMED })
            } finally {
                releaseParent.complete(Unit)
                run.cancelAndJoin(); independent?.cancelAndJoin()
                await { budget.occupiedSlots() == 0 }
            }
        }
    }

    @Test fun cancellationAtPreparationReturnClosesSessionCatalogAndModelBinding(): Unit = runBlocking {
        withService { service, _, imageTool ->
            val queue = LinkedBlockingQueue<Runnable>()
            val caller = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) { queue.add(block) }
            }
            val bridge = bridge(service)
            // Begin on this thread. The IO preparation's return is held by our dispatcher,
            // proving cancellation happens after allocation and before ownership is delivered.
            val run = async(caller, start = CoroutineStart.UNDISPATCHED) {
                bridge.runSubagent(subagentTask("prepare") { allowedTools = emptySet() })
            }
            val returnToCaller = queue.poll(10, TimeUnit.SECONDS)
            assertNotNull("Preparation must return to the caller", returnToCaller)
            val store = service.sessionStore!!
            val session = store.sessionPreviews().single().sessionId
            val runId = requireNotNull(store.runCatalogStore()).loadAllRunCatalogs().keys.single()
            assertNotNull(service.catalog.frozen(runId))
            assertNotNull(imageTool.configurations.image(runId))
            run.cancel()
            returnToCaller!!.run()
            withTimeout(10000) {
                while (!run.isCompleted) { queue.poll()?.run(); delay(5) }
            }
            assertTrue(run.isCancelled)
            assertNull("Cancelled preparation must release the frozen catalog", service.catalog.frozen(runId))
            assertTrue("Cancelled preparation must release its model binding", runCatching { imageTool.configurations.image(runId) }.isFailure)
            store.openHistory(session).use { assertEquals(listOf(Role.USER), it.runSnapshot().messages.map { message -> message.role }) }
        }
    }

    @Test fun preparationFailureAlsoClosesResources(): Unit = runBlocking {
        withService { service, _, imageTool ->
            val bridge = bridge(service, hooks = { error("preparation failed") })
            assertEquals("preparation failed", runCatching { bridge.runSubagent(subagentTask("prepare")) }.exceptionOrNull()!!.message)
            val store = service.sessionStore!!
            val session = store.sessionPreviews().single().sessionId
            val runId = requireNotNull(store.runCatalogStore()).loadAllRunCatalogs().keys.single()
            assertNull(service.catalog.frozen(runId))
            assertTrue(runCatching { imageTool.configurations.image(runId) }.isFailure)
            store.openHistory(session).close()
        }
    }

    private fun bridge(service: HostToolExecutionService, hooks: () -> AgentRunHooks = { AgentRunHooks.NONE }): HostSessionBridge {
        val provider = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow {
                emit(Events.started("r", "m"))
                if (request.tools.isNotEmpty() && request.messages.none { it.role == Role.TOOL }) {
                    emit(Events.toolStart(0, "wire", request.tools.single().name))
                    emit(Events.toolDelta(0, "{}")); emit(Events.end(0)); emit(Events.finished(FinishReason.TOOL_CALLS))
                } else { emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP)) }
            }
        }
        val image = OpenAiRunSnapshot(OpenAiProviderSettings("image", "http://localhost/v1", "image-m"), NoAuthCredentials)
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("local", "http://localhost/v1", "m"), NoAuthCredentials,
            protocol = "plugin", imageSnapshot = image, customProvider = { provider })
        return HostSessionBridge({ service }, HostBlobStore({ service }), { _, _ -> snapshot },
            { selected, reader -> selected.target(mediaReader = reader) }, hooksProvider = hooks)
    }

    private fun task(id: String) = subagentTask(id) { allowedTools = setOf("$PLUGIN/$id") }
    private fun tool(id: String, resource: String? = null, action: suspend () -> ToolResult) = object : Tool {
        override val id = id
        override val spec = ToolSpec(id, id, buildJsonObject { put("type", "object") },
            risk = ToolRisk.READ, parallelSafe = true, exclusiveResource = resource)
        override suspend fun call(args: JsonObject, env: ToolEnv) = action()
    }

    private suspend fun withService(block: suspend (HostToolExecutionService, PluginExecutionBudget, HostImageGenerationTool) -> Unit) {
        val root = Files.createTempDirectory("child-boundary").toFile()
        val budget = PluginExecutionBudget(processSlots = 2)
        try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
            val imageTool = HostImageGenerationTool(ImageAttachments(store.privateImages), { _, _ -> byteArrayOf(1) }, { it })
            val service = HostToolBridgeRoot(budget).initialize(imageTool = { imageTool },
                policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store }
            block(service, budget, imageTool)
        } } finally { budget.close(); root.deleteRecursively() }
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(10000) { while (!condition()) delay(5) }
    private companion object { const val PLUGIN = "io.example.boundary" }
}
