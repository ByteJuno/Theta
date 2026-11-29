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
            ScheduledChatContext(snapshot, ChatPromptSnapshot(), ChatTaskPresence.None), { true }, {}) }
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
            val firstRequest = f.host.ledger.pendingRecoveries().single()
            assertTrue(original.input.unattended)
            assertEquals(InstanceState.EXIT_CONFIRMED, original.instance!!.state)
            assertNull(original.isolation!!.resolution)
            assertTrue(runCatching { requireToolRecovery(original, session, active = true) }.isFailure)
            assertTrue(runCatching { requireToolRecovery(original.copy(instance = original.instance!!.copy(
                state = InstanceState.UNCONFIRMED)), session, active = false) }.isFailure)
            if (cold) {
                f.close(); f = Fixture(root); f.owner.open().join(); f.owner.select(session).join()
                assertEquals(firstRequest, f.host.ledger.pendingRecoveries().single())
                assertEquals(1, calls.get()) // opening the app never replays it
            }
            assertEquals(firstRequest, f.owner.state.value.scheduledRecoveries.single().request)
            assertTrue(recoveryActions(f.owner.state.value).isEmpty())
            // An independent occurrence still cannot acquire the unknown exclusive resource.
            assertEquals(ScheduledStatus.ATTENTION, f.run().status)
            assertEquals(1, calls.get())
            assertTrue(f.owner.state.value.pendingUnattended)
            if (f.owner.state.value.pending) f.owner.stop().join()
            assertFalse(f.owner.state.value.pendingUnattended)
            val blockedSession = f.owner.state.value.sessionId!!
            f.owner.recover(original.callId, firstRequest.id, RecoveryResolution.VERIFIED_CLEAR).join()
            assertNull(f.host.ledger.get(original.callId)!!.isolation!!.resolution) // wrong selected session
            f.owner.select(session).join()
            f.owner.recover(original.callId, "stale-request", RecoveryResolution.VERIFIED_CLEAR).join()
            assertNull(f.host.ledger.get(original.callId)!!.isolation!!.resolution)
            val before = requests.get()
            f.owner.recover(original.callId, firstRequest.id, RecoveryResolution.ACCEPTED_UNCERTAINTY).join()
            assertEquals(RecoveryResolution.ACCEPTED_UNCERTAINTY, f.host.ledger.get(original.callId)!!.isolation!!.resolution)
            assertEquals(before, requests.get()); assertEquals(1, calls.get())
            assertEquals(ScheduledStatus.ATTENTION, f.run().status)
            assertEquals(1, calls.get()) // accepting uncertainty did not release exclusive resources
            if (f.owner.state.value.pending) f.owner.stop().join()
            f.owner.select(session).join()
            val afterBlocked = requests.get()
            val current = f.owner.state.value.scheduledRecoveries.single().request
            assertNotEquals(firstRequest.id, current.id)
            f.owner.recover(original.callId, firstRequest.id, RecoveryResolution.VERIFIED_CLEAR).join()
            assertEquals(RecoveryResolution.ACCEPTED_UNCERTAINTY, f.host.ledger.get(original.callId)!!.isolation!!.resolution)
            f.owner.recover(original.callId, current.id, RecoveryResolution.VERIFIED_CLEAR).join()
            val cleared = f.host.ledger.get(original.callId)!!
            assertEquals(RecoveryResolution.VERIFIED_CLEAR, cleared.isolation!!.resolution)
            assertEquals(original.result, cleared.result); assertEquals(original.input, cleared.input)
            assertEquals(original.instance, cleared.instance)
            assertEquals(afterBlocked, requests.get()); assertTrue(f.owner.state.value.scheduledRecoveries.isEmpty())
            f.close(); f = Fixture(root); f.owner.open().join(); f.owner.select(session).join()
            assertTrue(f.owner.state.value.scheduledRecoveries.isEmpty())
            assertEquals(RecoveryResolution.VERIFIED_CLEAR, f.host.ledger.get(original.callId)!!.isolation!!.resolution)
            assertEquals(Effect.UNKNOWN, f.host.ledger.get(original.callId)!!.result!!.effect)
            // A new explicit request is admitted after verified-clear; no automatic retry was made.
            assertEquals(ScheduledStatus.COMPLETE, f.run().status)
            assertEquals(2, calls.get())
            assertTrue(f.store.records().filter { it.input.sessionId != blockedSession }.all { it.input.unattended })
        } finally { f.close() }
    }
}
