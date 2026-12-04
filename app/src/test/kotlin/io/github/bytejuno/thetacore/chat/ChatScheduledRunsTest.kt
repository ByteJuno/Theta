package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.automation.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChatScheduledRunsTest {
    @Test fun scheduledKernelAllowsAllRisksInFullAutoAndRejectsOptInAskOrDeny() = runBlocking {
        for (risk in listOf(ToolRisk.READ, ToolRisk.WRITE, ToolRisk.DEVICE_CONTROL, ToolRisk.ROOT)) {
            val root = Files.createTempDirectory("scheduled-kernel").toFile()
            val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
            val budget = PluginExecutionBudget()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val calls = AtomicInteger()
            val tool = object : Tool {
                override val id = "clock"
                override val spec = ToolSpec(id, "Task fixture", buildJsonObject { put("type", "object") }, risk = risk)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult { calls.incrementAndGet(); return ToolResult("ok", effect = ToolEffect.NONE) }
            }
            val host = HostToolBridgeRoot(budget, tool).initialize(policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store }
            val turns = AtomicInteger()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials) = flow {
                    assertEquals("scheduled", request.model)
                    assertTrue(request.system.orEmpty().contains("Bound persona"))
                    emit(Events.started("task", request.model))
                    if (turns.incrementAndGet() == 1) {
                        emit(Events.toolStart(0, "wire", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                        emit(Events.finished(FinishReason.TOOL_CALLS))
                    } else {
                        emit(Events.text(0, "Done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
            val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "scheduled"), ApiKeyCredentials("test"))
            val owner = ChatSessionOwner(scope, { host }, { error("Interactive model must not be used") },
                targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
            var session: String? = null
            try {
                val outcome = withTimeout(10_000) { owner.scheduledRuns.run("Read", ScheduledChatContext(snapshot,
                    ChatPromptSnapshot(persona = DataPersona("bound", "Bound", "Bound persona")), ChatTaskPresence.None), { true }, { session = it }) }
                assertNotNull(session)
                assertTrue(owner.state.value.records.values.all { it.input.unattended })
                assertEquals(1, calls.get())
                assertEquals(ScheduledStatus.COMPLETE, outcome.status)
                assertFalse(owner.state.value.active)
                owner.newSession().join() // Release the owner's history lease before reopening it.
                assertTrue(store.records().filter { it.input.sessionId == session }.all { it.input.unattended })
                store.openHistory(session!!).use { disk -> assertTrue(disk.page(null, 20).messages.isNotEmpty()) }
            } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
        }
        // Opt-in askTools still rejects in unattended scheduled runs.
        val root = Files.createTempDirectory("scheduled-ask-optin").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val calls = AtomicInteger()
        val tool = object : Tool {
            override val id = "clock"
            override val spec = ToolSpec(id, "Task fixture", buildJsonObject { put("type", "object") }, risk = ToolRisk.WRITE)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult { calls.incrementAndGet(); return ToolResult("ok", effect = ToolEffect.NONE) }
        }
        val host = HostToolBridgeRoot(budget, tool).initialize(
            policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }, askTools = { setOf("host/clock") })
        ) { store }
        val turns = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow {
                emit(Events.started("task", request.model))
                if (turns.incrementAndGet() == 1) {
                    emit(Events.toolStart(0, "wire", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "Done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "scheduled"), ApiKeyCredentials("test"))
        val owner = ChatSessionOwner(scope, { host }, { error("Interactive model must not be used") },
            targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
        try {
            val outcome = withTimeout(10_000) { owner.scheduledRuns.run("Write", ScheduledChatContext(snapshot,
                ChatPromptSnapshot(), ChatTaskPresence.None), { true }, {}) }
            assertEquals(0, calls.get())
            assertEquals(ScheduledStatus.ATTENTION, outcome.status)
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
    }
}
