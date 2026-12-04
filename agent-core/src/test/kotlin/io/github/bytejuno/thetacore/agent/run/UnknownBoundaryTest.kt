package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.nio.file.Files
import kotlin.test.*

/** Deterministic regressions for Open-1 boundary semantics after UNKNOWN / late-evidence outcomes. */
class UnknownBoundaryTest {
    @Test fun runningSiblingInternalReadAndWriteProceedAfterExitedUnknown() {
        for (risk in listOf(Risk.READ, Risk.WRITE)) Fixture().use { f ->
            val a = f.claim(f.ready(f.input(definition(Risk.WRITE, resource = "screen"))))
            val b = f.claim(f.ready(f.input(definition().copy(toolKey = "reader/tool", owner = "reader"))))
            assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(b.record.callId, b.ticket!!.attemptId, Risk.READ))
            f.ledger.complete(a.record.callId, a.ticket!!.attemptId, Status.FAILED, "uncertain")
            assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(b.record.callId, b.ticket.attemptId, risk))
            assertNull(f.ledger.get(b.record.callId)!!.pending)
        }
    }

    @Test fun strictOptInInternalApprovalRemainsValidAfterSiblingExitedUnknown() {
        Fixture(policy = ApprovalPolicy(mode = { ApprovalMode.STRICT })).use { f ->
            val a = f.claim(f.ready(f.input(definition(Risk.WRITE, resource = "screen"))))
            val b = f.claim(f.ready(f.input(definition().copy(toolKey = "reader/tool", owner = "reader"))))
            val pending = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(b.record.callId, b.ticket!!.attemptId, Risk.WRITE)).record.pending!!
            f.ledger.complete(a.record.callId, a.ticket!!.attemptId, Status.FAILED, "uncertain")
            val resolved = assertIs<Mutation.Applied>(f.ledger.resolveApproval(b.record.callId, pending, Decision.ALLOW_ONCE)).record
            assertNull(resolved.pending)
            assertIs<Mutation.AlreadyApplied>(f.ledger.checkRiskApproval(b.record.callId, b.ticket.attemptId, pending.id))
        }
    }

    @Test fun serialClaimProceedsWithoutUnknownApprovalLockAfterParallelUnknown() = runTest {
        val f = RunFixture(listOf(testDefinition("a", parallel = true, risk = Risk.WRITE), testDefinition("b", risk = Risk.WRITE)))
        val asked = mutableListOf<ApprovalRequest>()
        f.approve = { asked += it; Decision.ALLOW_ONCE }
        f.onSubmit = { t -> if (t.definition.name == "b") f.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "done") }
        f.onAwait = { id ->
            val r = f.ledger.get(id)!!
            if (!r.state.terminal) f.ledger.complete(id, r.instance!!.attemptId, Status.FAILED, "uncertain")
        }
        val provider = ScriptProvider(listOf(calls("a", "b"), answer()))
        assertEquals(RunState.COMPLETED, f.loop(provider).run().state)
        assertEquals(listOf("a", "b"), f.submitted.map { it.definition.name })
        assertTrue(asked.isEmpty())
        assertEquals(2, provider.requests.size)
    }

    @Test fun optInAskToolDeniedDoesNotSubmitSerialWrite() = runTest {
        val f = RunFixture(
            listOf(testDefinition("a", parallel = true, risk = Risk.WRITE), testDefinition("b", risk = Risk.WRITE)),
            policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }, askTools = { setOf("test/b") }),
        )
        f.onSubmit = { t -> f.ledger.complete(t.callId, t.attemptId, Status.FAILED, "uncertain") }
        f.approve = { Decision.DENY }
        assertEquals(RunState.COMPLETED, f.loop(ScriptProvider(listOf(calls("a", "b"), answer()))).run().state)
        assertEquals(listOf("a"), f.submitted.map { it.definition.name })
        assertEquals(Status.REJECTED, f.store.records().last().state)
        assertNull(f.store.records().last().instance)
    }

    @Test fun unattendedFullAutoAllowsFollowUpWriteAfterUnknownWithoutLock() = runTest {
        Fixture().use { f ->
            val old = f.claim(f.ready(f.input(definition(Risk.WRITE))))
            f.ledger.complete(old.record.callId, old.ticket!!.attemptId, Status.FAILED, "uncertain")
            val next = f.prepare(f.input(definition(Risk.WRITE), args = "{\"new\":true}", unattended = true))
            assertEquals(Status.READY, next.state)
            f.reopen()
            val p = ScriptProvider(listOf(answer()))
            assertEquals(RunState.COMPLETED, emptyLoop(f, MemoryRunHistory(), p, unattended = true).run().state)
            assertEquals(1, p.requests.size)
        }
    }

    private fun assertReconciliationOnly(request: ChatRequest, id: String) {
        val result = request.messages.flatMap { it.parts }.filterIsInstance<ContentPart.ToolResult>().single { it.callId == id }
        assertTrue(result.text.contains("\"status\":\"timed_out\""))
        assertTrue(result.text.contains("\"effect\":\"none\""))
        val notices = request.messages.flatMap { it.parts }.filterIsInstance<ContentPart.Text>()
            .filter { it.text.contains(id) && it.text.contains("Side effects are unknown") }
        assertTrue(notices.isEmpty(), "Late evidence is reconciliation only, not another message channel")
        assertFalse(result.text.contains("Side effects are unknown"))
        assertFalse(request.messages.zipWithNext().any { (a, b) -> a.role == Role.TOOL && b.role == Role.USER })
        val roles = request.messages.map { it.role }
        val start = if (roles.first() == Role.USER) 1 else 0
        assertEquals(listOf(Role.ASSISTANT, Role.TOOL), roles.drop(start).take(2))
        assertTrue(roles.drop(start + 2).all { it == Role.ASSISTANT })
        validateHistory(request.messages)
    }

    @Test fun lateReadUnknownRemainsEvidenceOnlyInActualNextModelRequest() = runTest {
        val f = RunFixture(listOf(testDefinition("read")))
        f.onSubmit = { t ->
            f.ledger.timeout(t.callId)
            f.ledger.complete(t.callId, t.attemptId, Status.FAILED, "late unknown", Effect.UNKNOWN)
        }
        val p = ScriptProvider(listOf(calls("read"), answer()))
        assertEquals(RunState.COMPLETED, f.loop(p).run().state)
        assertReconciliationOnly(p.requests[1], f.submitted.single().callId)
        assertEquals(Effect.NONE, f.ledger.get(f.submitted.single().callId)!!.result!!.effect)
    }

    @Test fun lateUnknownAfterProviderReceivedResultAddsNoMessageAndDoesNotBlockNextWrite() = runTest {
        val f = RunFixture(listOf(testDefinition("read"), testDefinition("write", risk = Risk.WRITE)))
        val asked = mutableListOf<ApprovalRequest>()
        f.approve = { asked += it; Decision.ALLOW_ONCE }
        f.onSubmit = { t ->
            if (t.definition.name == "read") {
                f.ledger.timeout(t.callId)
                f.ledger.recordActualExit(t.callId, t.attemptId, "exit")
            } else f.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "written")
        }
        val script = ScriptProvider(listOf(calls("read"), calls("write"), answer()))
        val provider = object : ModelProvider by script {
            override fun chat(request: ChatRequest, auth: Credentials): kotlinx.coroutines.flow.Flow<ModelEvent> {
                val response = script.chat(request, auth)
                if (script.requests.size == 2) {
                    val before = f.history.snapshot()
                    val t = f.submitted.single()
                    val result = f.ledger.get(t.callId)!!.result
                    f.ledger.complete(t.callId, t.attemptId, Status.FAILED, "late unknown", Effect.UNKNOWN)
                    assertEquals(before, f.history.snapshot())
                    assertEquals(result, f.ledger.get(t.callId)!!.result)
                }
                return response
            }
        }
        assertEquals(RunState.COMPLETED, f.loop(provider).run().state)
        val id = f.submitted.first().callId
        assertReconciliationOnly(script.requests[1], id)
        assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.TOOL, Role.ASSISTANT, Role.TOOL),
            script.requests[2].messages.map { it.role })
        assertTrue(asked.isEmpty())
        val results = script.requests[2].messages.flatMap { it.parts }.filterIsInstance<ContentPart.ToolResult>()
        assertEquals(1, results.count { it.callId == id })
        assertEquals(ModelResultText.project(f.ledger.get(id)!!.result!!), results.first().text)
        assertTrue(results.first().text.contains("\"effect\":\"none\""))
        assertTrue(script.requests[2].messages.flatMap { it.parts }.filterIsInstance<ContentPart.Text>()
            .none { it.text.contains("Side effects are unknown") })
    }

    @Test fun lateEvidenceAfterCommittedPairAndStalePendingReopensWithoutMismatch() = runTest {
        Fixture().use { f ->
            val input = f.input(definition())
            val a = f.claim(f.ready(input))
            f.ledger.timeout(a.record.callId)
            f.ledger.recordActualExit(a.record.callId, a.ticket!!.attemptId, "exit")
            val canonical = f.ledger.get(a.record.callId)!!.result
            val path = Files.createTempDirectory("unknown-paired-history")
            val assistant = message(Role.ASSISTANT, toolCallPart(input.binding, input.modelName, input.argsJson))
            val identity = RunIdentity("chain", "session", input.runId)
            TestRunHistory.create(path, "session", Durability.PROCESS_CRASH_ONLY).close()
            TestRunHistory.open(path, Durability.PROCESS_CRASH_ONLY).use { h -> h.prepareStep(0, identity, "step", assistant) }
            TestRunHistory.open(path, Durability.PROCESS_CRASH_ONLY) {
                if (it.file == "append" && it.stage == HistoryWriteStage.AFTER_COMMIT) error("stop after commit before pending removal")
            }.use { h -> assertFails { h.append(0, listOf(assistant, f.ledger.resultsForStep("session", input.runId, "step", listOf(a.record.callId))!!)) } }
            f.ledger.complete(a.record.callId, a.ticket.attemptId, Status.FAILED, "late unknown", Effect.UNKNOWN)
            f.reopen()
            TestRunHistory.open(path, Durability.PROCESS_CRASH_ONLY).use { h ->
                assertTrue(h.recoverPending(f.ledger).recovered)
                assertEquals(1, h.revision())
                val p = ScriptProvider(listOf(answer()))
                assertEquals(RunState.COMPLETED, emptyLoop(f, h, p).run().state)
                assertReconciliationOnly(p.requests.single(), a.record.callId)
                assertEquals(canonical, f.ledger.get(a.record.callId)!!.result)
            }
            TestRunHistory.open(path, Durability.PROCESS_CRASH_ONLY).use { h ->
                val p = ScriptProvider(listOf(answer()))
                assertEquals(RunState.COMPLETED, emptyLoop(f, h, p).run().state)
                assertReconciliationOnly(p.requests.single(), a.record.callId)
            }
            path.toFile().deleteRecursively()
        }
    }

    private fun emptyLoop(f: Fixture, history: RunHistory, p: ScriptProvider, unattended: Boolean = false) = AgentRunLoop(
        RunIdentity("chain", "session", "resumed", unattended), ModelTarget("provider", p, Credentials { "fake" }),
        chatRequest("m") {}, history, LedgerToolExecutor(f.ledger, f.gate, emptyList(), object : ToolExecutionBridge {
            override fun submit(ticket: ExecutionTicket) = error("No submission")
            override suspend fun awaitTerminal(callId: String) = error("No await")
            override fun requestCancel(callId: String) = error("No cancellation")
        }))

    @Test fun unattendedInternalUpgradeSucceedsUnderFullAutoAndDeniesOnlyWhenExplicitlyAskTool() = runTest {
        Fixture().use { f ->
            val old = f.claim(f.ready(f.input(definition(Risk.WRITE))))
            f.ledger.complete(old.record.callId, old.ticket!!.attemptId, Status.FAILED, "uncertain")
            val input = f.input(definition().copy(toolKey = "reader/tool"), unattended = true)
            val a = f.claim(f.ready(input))
            assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(a.record.callId, a.ticket!!.attemptId, Risk.WRITE))
            assertEquals(Risk.WRITE, f.ledger.get(a.record.callId)!!.effectiveRisk)
            f.ledger.complete(a.record.callId, a.ticket.attemptId, Status.SUCCEEDED, "write complete", Effect.APPLIED)
        }
        Fixture(policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }, askTools = { setOf("reader/tool") })).use { f ->
            val input = f.input(definition().copy(toolKey = "reader/tool"), unattended = true)
            val rejected = f.prepare(input)
            assertEquals(Status.REJECTED, rejected.state)
        }
    }
}
