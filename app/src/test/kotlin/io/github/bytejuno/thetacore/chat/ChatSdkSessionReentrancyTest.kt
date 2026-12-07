package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChatSdkSessionReentrancyTest {
    @Test fun toolCannotWaitForMessageQueuedBehindItself() = selfSend(nested = false)
    @Test fun childToolCannotWaitForMessageQueuedBehindItsAncestor() = selfSend(nested = true)

    private fun selfSend(nested: Boolean): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-session-reentrancy").toFile()
        val budget = PluginExecutionBudget(processSlots = 1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val failure = CompletableDeferred<Throwable?>()
        val requests = AtomicInteger()
        val diagnostics = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        lateinit var bridge: HostSessionBridge
        var parentSession = ""
        suspend fun sendToParent(): ToolResult {
            failure.complete(runCatching { bridge.sendMessage(parentSession, "follow-up") }.exceptionOrNull())
            return ToolResult("handled", effect = ToolEffect.NONE)
        }
        val leaf = object : Tool {
            override val id = "leaf"
            override val spec = ToolSpec(id, id, buildJsonObject { put("type", "object") },
                risk = ToolRisk.READ, timeoutMs = 60_000, parallelSafe = true)
            override suspend fun call(args: JsonObject, env: ToolEnv) = sendToParent()
        }
        val parent = object : Tool {
            override val id = "parent"
            override val spec = leaf.spec.copy(name = id)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                if (!nested) return sendToParent()
                val result = bridge.runSubagent(subagentTask("child") { allowedTools = setOf("io.example.reentrant/leaf") })
                assertEquals(SubagentStatus.COMPLETED, result.status)
                return ToolResult("child finished", effect = ToolEffect.NONE)
            }
        }
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow {
                emit(Events.started("r-${requests.incrementAndGet()}", "model"))
                if (request.messages.none { it.role == Role.TOOL }) {
                    val child = request.messages.flatMap { it.parts }.filterIsInstance<ContentPart.Text>().any { it.text == "child" }
                    emit(Events.toolStart(0, "wire", if (child) request.tools.single().name else "host_clock"))
                    emit(Events.toolDelta(0, "{}")); emit(Events.end(0)); emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        var owner: ChatSessionOwner? = null
        try {
            val service = HostToolBridgeRoot(budget, parent).initialize(
                policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }), totalTimeoutMillis = { null }) { store }
            service.catalog.registerPlugin("io.example.reentrant", "1", leaf, leaf.id)
            val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), NoAuthCredentials)
            val chat = ChatSessionOwner(scope, { service }, { snapshot }, diagnostics::add,
                { ModelTarget("test", model, NoAuthCredentials) }).also { owner = it }
            bridge = HostSessionBridge({ service }, HostBlobStore({ service }), { _, _ -> snapshot },
                { _, _ -> ModelTarget("test", model, NoAuthCredentials) }, sendToSession = chat.sdkSessions::send)
            chat.open().join()
            parentSession = requireNotNull(chat.state.value.sessionId)
            chat.send("start").join()
            val rejected = withTimeout(5000) { failure.await() }
            assertTrue(rejected.toString(), rejected is IllegalStateException)
            assertTrue(rejected!!.message.orEmpty().contains("ancestor tool call"))
            withTimeout(5000) { while (chat.state.value.active || budget.occupiedSlots() > 0) delay(10) }
            assertNull(chat.state.value.queued)
            assertEquals(listOf("start"), chat.state.value.messages.filter { it.role == Role.USER }
                .flatMap { it.parts }.filterIsInstance<ContentPart.Text>().map { it.text })
            assertEquals(if (nested) 4 else 2, requests.get())
            assertTrue(store.records().all { it.state == Status.SUCCEEDED && it.instance?.state == InstanceState.EXIT_CONFIRMED })
            assertTrue(diagnostics.toString(), diagnostics.isEmpty())
        } finally {
            owner?.let { chat ->
                chat.stop().join()
                withTimeout(5000) { while (chat.state.value.active) delay(10) }
            }
            scope.coroutineContext[Job]!!.cancelAndJoin()
            withTimeout(5000) { while (budget.occupiedSlots() > 0) delay(10) }
            budget.close(); store.close(); root.deleteRecursively()
        }
    }
}
