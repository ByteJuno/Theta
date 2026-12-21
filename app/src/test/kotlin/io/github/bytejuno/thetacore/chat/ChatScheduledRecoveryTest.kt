package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.automation.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChatScheduledRecoveryTest {
    private val calls = AtomicInteger()
    private val requests = AtomicInteger()
    private val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "test"), ApiKeyCredentials("test"))
    private inner class Fixture(root: File) {
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val tool = object : Tool {
            override val id = "clock"
            override val spec = ToolSpec(id, "Shared resource", buildJsonObject { put("type", "object") },
                risk = ToolRisk.READ, exclusiveResource = "scheduled-resource")
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                val n = calls.incrementAndGet()
                return ToolResult("effect-$n", effect = if (n == 1) ToolEffect.UNKNOWN else ToolEffect.NONE)
            }
        }
        val host = runBlocking { HostToolBridgeRoot(budget, tool).initialize(policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store } }
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow {
                requests.incrementAndGet()
                emit(Events.started("task", request.model))
                if (request.messages.none { it.role == Role.TOOL }) {
                    emit(Events.toolStart(0, "wire", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else { emit(Events.text(0, "Done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP)) }
            }
        }
        val owner = ChatSessionOwner(scope, { host }, { snapshot }, targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
        suspend fun run() = withTimeout(10_000) { owner.scheduledRuns.run("Read",
            ScheduledChatContext(snapshot, ChatPromptSnapshot(), ChatTaskPresence.None, testArchive()), { true }, {}) }
        suspend fun close() { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
    }

    @Test fun stoppedUnattendedEffectsRequireExplicitCurrentRecovery() = recovery(false)
    @Test fun stoppedUnattendedEffectsUseSameRecoveryAfterColdStart() = recovery(true)

    private fun recovery(cold: Boolean) = runBlocking {
        val root = Files.createTempDirectory("scheduled-recovery").toFile()
        var f = Fixture(root)
        try {
            assertEquals(ScheduledStatus.ATTENTION, f.run().status)
            val original = f.store.records().single()
            val session = original.input.sessionId
            if (!cold) f.owner.select(session).join()
            assertTrue(original.input.unattended)
            assertEquals(InstanceState.EXIT_CONFIRMED, original.instance!!.state)
            assertEquals(Effect.UNKNOWN, original.result!!.effect)
            // Under Open-1, exited UNKNOWN effects do not lock subsequent scheduled runs or require manual recovery.
            assertTrue(f.host.ledger.pendingRecoveries().isEmpty())
            if (cold) {
                f.close(); f = Fixture(root); f.owner.open().join(); f.owner.select(session).join()
                assertTrue(f.host.ledger.pendingRecoveries().isEmpty())
                assertEquals(1, calls.get()) // opening the app never replays it
            }
            assertTrue(f.owner.state.value.scheduledRecoveries.isEmpty())
            assertTrue(recoveryActions(f.owner.state.value).isEmpty())
            // A subsequent occurrence runs normally without manual recovery lock.
            assertEquals(ScheduledStatus.COMPLETE, f.run().status)
            assertEquals(2, calls.get())
            assertEquals(Effect.UNKNOWN, f.host.ledger.get(original.callId)!!.result!!.effect)
            assertTrue(f.store.records().all { it.input.unattended })
        } finally { f.close() }
    }
}
