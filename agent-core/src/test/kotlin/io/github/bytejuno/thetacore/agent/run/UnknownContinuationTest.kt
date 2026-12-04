package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.*

class UnknownContinuationTest {
    private fun RunFixture.failUnknown(ticket: ExecutionTicket) {
        assertEquals(Status.RUNNING, ledger.get(ticket.callId)!!.state)
        assertEquals(ticket.attemptId, store.records().single { it.callId == ticket.callId }.instance!!.attemptId)
        assertIs<Mutation.Applied>(ledger.complete(ticket.callId, ticket.attemptId, Status.FAILED, "ordinary failure"))
    }

    @Test fun exitedUnknownAllowsNextDifferentResourceReadWhileLiveUnconfirmedSerialPauses() = runTest {
        // Exited UNKNOWN does NOT block sibling or subsequent tools.
        val exited = RunFixture(listOf(
            testDefinition("write", parallel = false, risk = Risk.WRITE).copy(exclusiveResource = "screen"),
            testDefinition("read", parallel = false).copy(exclusiveResource = "files")))
        exited.onSubmit = { t ->
            if (t.definition.name == "write") exited.failUnknown(t)
            else exited.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "read ok")
        }
        val p1 = ScriptProvider(listOf(calls("write", "read"), answer()))
        assertEquals(RunState.COMPLETED, exited.loop(p1).run().state)
        assertEquals(listOf("write", "read"), exited.submitted.map { it.definition.name })
        validateHistory(exited.history.snapshot().messages)

        // Still-running UNCONFIRMED serial call pauses before submitting the next serial call in the step.
        val live = RunFixture(listOf(
            testDefinition("write", parallel = false, risk = Risk.WRITE).copy(exclusiveResource = "screen"),
            testDefinition("read", parallel = false).copy(exclusiveResource = "files")))
        live.onSubmit = { t -> live.ledger.recordOutcome(t.callId, t.attemptId, Status.FAILED, "uncertain") }
        val p2 = ScriptProvider(listOf(calls("write", "read"), answer()))
        assertEquals(RunState.PAUSED, live.loop(p2).run().state)
        assertEquals(listOf("write"), live.submitted.map { it.definition.name })
        assertEquals(Status.CANCELLED, live.store.records().last().state)
        validateHistory(live.history.snapshot().messages)
    }

    @Test fun invalidArgumentsStayRejectedWhileValidSiblingExecutes() = runTest {
        val f = RunFixture(listOf(testDefinition("write", risk = Risk.WRITE)))
        f.onSubmit = { f.failUnknown(it) }
        val batch = listOf(Events.started("r", "m"),
            Events.toolStart(0, "bad", "write"), Events.toolDelta(0, "[]"), Events.end(0),
            Events.toolStart(1, "valid", "write"), Events.toolDelta(1, "{\"new\":true}"), Events.end(1),
            Events.finished(FinishReason.TOOL_CALLS))
        val p = ScriptProvider(listOf(batch, answer()))
        val history = MemoryRunHistory()
        val loop = AgentRunLoop(RunIdentity("chain", "session", "unattended", true),
            ModelTarget("provider", p, Credentials { "fake" }), f.request(), history,
            LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge, RunApprovals { fail("No prompt") }))
        assertEquals(RunState.COMPLETED, loop.run().state)
        assertEquals(2, p.requests.size)
        val rejected = f.store.records().single { it.state == Status.REJECTED }
        assertTrue(rejected.result!!.text.contains("Invalid arguments"))
        assertFalse(f.ledger.rejectedUnknownUnattended(rejected.callId))
        validateHistory(history.snapshot().messages)
    }

    @Test fun exitedUnknownReturnsExplicitModelNoticeAndContinuesWithoutLock() = runTest {
        val f = RunFixture(listOf(testDefinition("write", risk = Risk.WRITE), testDefinition("read")))
        val approvals = mutableListOf<ApprovalRequest>()
        f.approve = { approvals += it; Decision.ALLOW_ONCE }
        f.onSubmit = { t ->
            if (t.definition.name == "write") f.failUnknown(t)
            else f.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "observed")
        }
        val p = ScriptProvider(listOf(calls("write"), calls("read"), answer()))
        assertEquals(RunState.COMPLETED, f.loop(p).run().state)
        assertEquals(listOf("write", "read"), f.submitted.map { it.definition.name })
        assertTrue(approvals.isEmpty())
        val result = p.requests[1].messages.flatMap { it.parts }.filterIsInstance<ContentPart.ToolResult>().single()
        assertTrue(result.text.contains("\"effect\":\"unknown\""))
        assertTrue(result.text.contains("Side effects are unknown"))
        assertTrue(result.text.contains("verify the outcome before retrying"))
        assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.TOOL), p.requests[1].messages.map { it.role })
        assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.TOOL, Role.ASSISTANT, Role.TOOL),
            p.requests[2].messages.map { it.role })
        assertTrue(result.isError)
        validateHistory(f.history.snapshot().messages)
    }

    @Test fun everyHigherRiskProceedsDirectlyAfterUnknownUnderFullAuto() = runTest {
        for (risk in listOf(Risk.WRITE, Risk.DEVICE_CONTROL, Risk.ROOT)) {
            val f = RunFixture(listOf(testDefinition("uncertain", risk = Risk.WRITE), testDefinition("next", risk = risk)))
            val asked = mutableListOf<ApprovalRequest>()
            f.approve = { asked += it; Decision.ALLOW_ONCE }
            f.onSubmit = { t ->
                if (t.definition.name == "uncertain") f.failUnknown(t)
                else f.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "done")
            }
            val p = ScriptProvider(listOf(calls("next"), calls("uncertain"), calls("next", args = "{\"n\":1}"),
                calls("next", args = "{\"n\":2}"), answer()))
            assertEquals(RunState.COMPLETED, f.loop(p).run().state)
            assertTrue(asked.isEmpty(), "Expected no forced approval for $risk after UNKNOWN")
            assertEquals(4, f.submitted.size)
        }
    }

    @Test fun liveUnconfirmedInstancePausesUntilActualExitWhileExitedResourceContinues() = runTest {
        val d = testDefinition("write", risk = Risk.WRITE).copy(exclusiveResource = "screen")
        val f = RunFixture(listOf(d))
        f.onSubmit = { t -> f.ledger.recordOutcome(t.callId, t.attemptId, Status.FAILED, "failed") }
        val p = ScriptProvider(listOf(calls("write"), answer()))
        assertEquals(RunState.PAUSED, f.loop(p).run().state)
        assertEquals(1, p.requests.size)
        val ticket = f.submitted.single()
        // Still paused while live instance hasn't exited
        val waiting = ScriptProvider(listOf(answer()))
        assertEquals(RunState.PAUSED, f.loop(waiting).run().state)
        assertTrue(waiting.requests.isEmpty())
        // Once actual exit occurs, subsequent calls continue immediately without manual clearance
        f.ledger.recordActualExit(ticket.callId, ticket.attemptId, "worker exited")
        val resumed = ScriptProvider(listOf(answer()))
        assertEquals(RunState.COMPLETED, f.loop(resumed).run().state)
        assertEquals(1, resumed.requests.size)
    }

    @Test fun unattendedFullAutoProceedsAfterUnknownWithoutRejection() = runTest {
        val f = RunFixture(listOf(testDefinition("write", risk = Risk.WRITE)))
        f.onSubmit = { f.failUnknown(it) }
        assertEquals(RunState.COMPLETED, f.loop(ScriptProvider(listOf(calls("write"), answer()))).run().state)
        f.onSubmit = { f.ledger.complete(it.callId, it.attemptId, Status.SUCCEEDED, "ok") }
        val p = ScriptProvider(listOf(calls("write", args = "{\"new\":true}"), answer()))
        val history = MemoryRunHistory(listOf(message(Role.USER, textPart("checkpoint continuation"))))
        val executor = LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge, RunApprovals { fail("Unattended prompt") })
        val loop = AgentRunLoop(RunIdentity("chain", "session", "resumed", true),
            ModelTarget("provider", p, Credentials { "fake" }), f.request(), history, executor)
        assertEquals(RunState.COMPLETED, loop.run().state)
        assertEquals(2, p.requests.size)
        assertEquals(2, f.submitted.size)
        validateHistory(history.snapshot().messages)
    }

    @Test fun coldRecoveryAutoClearsStuckInstancesAndContinuesImmediately() = runTest {
        for (resource in listOf(null, "screen")) Fixture().use { f ->
            val d = testDefinition("write", risk = Risk.WRITE).copy(exclusiveResource = resource)
            val active = f.claim(f.ready(f.input(d)))
            f.ledger.timeout(active.record.callId)
            f.reopen()
            assertFalse(f.ledger.get(active.record.callId)!!.recoveryPending)
            assertEquals(InstanceState.EXIT_CONFIRMED, f.ledger.get(active.record.callId)!!.instance!!.state)
            assertTrue(f.ledger.pendingRecoveries().isEmpty())
            fun loop(p: ScriptProvider) = AgentRunLoop(RunIdentity("chain", "session", "resume"),
                ModelTarget("provider", p, Credentials { "fake" }), chatRequest("m") {}, MemoryRunHistory(),
                LedgerToolExecutor(f.ledger, f.gate, emptyList(), object : ToolExecutionBridge {
                    override fun submit(ticket: ExecutionTicket) = error("No tool expected")
                    override suspend fun awaitTerminal(callId: String) = error("No tool expected")
                    override fun requestCancel(callId: String) = error("No tool expected")
                }))
            val resumed = ScriptProvider(listOf(answer()))
            assertEquals(RunState.COMPLETED, loop(resumed).run().state)
            assertEquals(1, resumed.requests.size)
        }
    }

    @Test fun internalWriteAfterUnknownAutoApprovesUnderFullAuto() = runTest {
        val f = RunFixture(listOf(testDefinition("uncertain", risk = Risk.WRITE), testDefinition("upgrade")))
        f.onSubmit = { t ->
            if (t.definition.name == "uncertain") f.failUnknown(t)
            else {
                val r = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(t.callId, t.attemptId, Risk.DEVICE_CONTROL)).record
                assertNull(r.pending)
                assertEquals(Risk.DEVICE_CONTROL, f.store.records().single { it.callId == t.callId }.effectiveRisk)
                f.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "done")
            }
        }
        val p = ScriptProvider(listOf(calls("upgrade"), calls("uncertain"), calls("upgrade", args = "{\"n\":1}"),
            calls("upgrade", args = "{\"n\":2}"), answer()))
        assertEquals(RunState.COMPLETED, f.loop(p).run().state)
        assertEquals(4, f.submitted.size)
    }

    @Test fun lateEvidenceKeepsSingleTerminalResultWithoutLockingSubsequentCalls() = runTest {
        val f = RunFixture(listOf(testDefinition("write", risk = Risk.WRITE), testDefinition("next", risk = Risk.WRITE)))
        val asked = mutableListOf<ApprovalRequest>()
        f.approve = { asked += it; Decision.ALLOW_ONCE }
        f.onSubmit = { t ->
            if (t.definition.name == "write") {
                f.ledger.timeout(t.callId)
                f.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "late success", Effect.APPLIED)
            } else f.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "done")
        }
        val p = ScriptProvider(listOf(calls("next"), calls("write"), answer()))
        assertEquals(RunState.COMPLETED, f.loop(p).run().state)
        val t = f.submitted.last()
        val before = f.ledger.get(t.callId)!!
        assertEquals(Status.TIMED_OUT, before.state)
        assertEquals(Effect.UNKNOWN, before.result!!.effect)
        assertEquals(Effect.APPLIED, before.evidence.single().outcome!!.effect)
        f.ledger.complete(t.callId, t.attemptId, Status.FAILED, "new uncertainty", Effect.UNKNOWN)
        val after = f.ledger.get(t.callId)!!
        assertEquals(before.result, after.result)
        assertEquals(2, after.evidence.size)
        assertEquals(1, f.history.snapshot().messages.flatMap { it.parts }.filterIsInstance<ContentPart.ToolResult>().count { it.callId == t.callId })
        assertEquals(RunState.COMPLETED, f.loop(ScriptProvider(listOf(calls("next", args = "{\"new\":true}"), answer()))).run().state)
        assertTrue(asked.isEmpty())
    }

    @Test fun hotUpdatedDefinitionAdoptsSmoothlyDuringRun() = runTest {
        val d = testDefinition("next", risk = Risk.WRITE)
        val f = RunFixture(listOf(testDefinition("write", risk = Risk.WRITE), d))
        f.onSubmit = { t ->
            if (t.definition.name == "write") {
                f.failUnknown(t)
                f.gate.install(d.copy(version = "2"))
            } else f.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "hot updated")
        }
        val p = ScriptProvider(listOf(calls("write"), calls("next"), answer()))
        assertEquals(RunState.COMPLETED, f.loop(p).run().state)
        assertEquals(2, f.submitted.size)
        assertEquals("2", f.submitted.last().definition.version)
        assertEquals(Status.SUCCEEDED, f.store.records().last().state)
    }

    @Test fun effectiveUpgradeAndNewRunWithCheckpointHistoryContinueSmoothly() = runTest {
        val f = RunFixture(listOf(testDefinition("upgrade"), testDefinition("read"), testDefinition("write", risk = Risk.WRITE)))
        val asked = mutableListOf<ApprovalRequest>()
        f.approve = { asked += it; Decision.ALLOW_ONCE }
        f.onSubmit = { t ->
            if (t.definition.name == "upgrade") {
                assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(t.callId, t.attemptId, Risk.WRITE))
                assertEquals(Risk.WRITE, f.ledger.get(t.callId)!!.effectiveRisk)
                f.failUnknown(t)
            } else f.ledger.complete(t.callId, t.attemptId, Status.SUCCEEDED, "done")
        }
        assertEquals(RunState.COMPLETED, f.loop(ScriptProvider(listOf(calls("write"), calls("upgrade"), answer()))).run().state)
        val history = MemoryRunHistory(listOf(message(Role.USER, textPart("checkpoint summary; continue same task"))))
        val p = ScriptProvider(listOf(calls("read"), calls("write", args = "{\"new\":true}"), answer()))
        val executor = LedgerToolExecutor(f.ledger, f.gate, f.definitions, f.bridge, RunApprovals { asked += it; Decision.ALLOW_ONCE })
        val loop = AgentRunLoop(RunIdentity("chain", "session", "continuation"),
            ModelTarget("provider", p, Credentials { "fake" }), f.request(), history, executor, initialSteps = 3)
        assertEquals(RunState.COMPLETED, loop.run().state)
        assertTrue(asked.isEmpty())
        assertEquals(listOf("write", "upgrade", "read", "write"), f.submitted.map { it.definition.name })
    }
}
