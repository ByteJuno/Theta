package io.github.bytejuno.thetacore.agent.ledger

import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.*

class RuntimeDecisionTest {
    @Test fun currentDenialSurvivesDefinitionPolicyAndUnknownChangesForInitialAndInternalRequests(): Unit {
        for (internal in listOf(false, true)) for (stale in listOf(false, true)) {
            var denied = false
            Fixture(ApprovalPolicy(denied = { denied }, mode = { ApprovalMode.STRICT })).use { f ->
                val d = definition(Risk.WRITE)
                val initial = f.prepare(f.input(d))
                val running = if (internal) f.claim(f.approve(initial)) else null
                val ask = if (internal) assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(
                    initial.callId, running!!.ticket!!.attemptId, Risk.ROOT)).record.pending!! else initial.pending!!
                val other = f.claim(f.ready(f.input(definition().copy(toolKey = "other/tool", owner = "other"))))
                f.ledger.complete(other.record.callId, other.ticket!!.attemptId, Status.FAILED, "unknown", Effect.UNKNOWN)
                denied = true
                if (stale) f.gate.install(d.copy(description = "changed")) else f.gate.beginRefresh(d.toolKey)
                val before = f.ledger.get(initial.callId)!!
                assertIs<Mutation.Conflict>(f.ledger.resolveApproval(initial.callId, ask.copy(summary = "forged"), Decision.DENY))
                assertIs<Mutation.Conflict>(f.ledger.decideApproval(initial.callId, "obsolete", Decision.DENY))
                val result = assertIs<Mutation.Applied>(f.ledger.decideApproval(initial.callId, ask.id, Decision.DENY)).record
                assertNull(result.pending)
                assertEquals(ApprovalReceipt(ask, Decision.DENY), result.receipts.last())
                assertEquals(before.effectiveRisk, result.effectiveRisk)
                assertEquals(before.instance, result.instance)
                assertEquals(if (internal) Status.RUNNING else Status.REJECTED, result.state)
                if (internal) assertIs<Mutation.Blocked>(f.ledger.checkRiskApproval(
                    result.callId, running!!.ticket!!.attemptId, ask.id))
                else assertEquals(Effect.NONE, result.result!!.effect)
                assertIs<Mutation.Conflict>(f.ledger.decideApproval(result.callId, ask.id, Decision.ALLOW_ONCE))
                f.reopen()
                assertEquals(ApprovalReceipt(ask, Decision.DENY), f.ledger.get(result.callId)!!.receipts.last())
            }
        }
    }

    @Test fun runtimeConsumptionRechecksRootLongTermSwitchButPreservesOnceAndNonRoot(): Unit {
        for (risk in listOf(Risk.ROOT, Risk.WRITE)) {
            for (decision in listOf(Decision.ALLOW_SESSION, Decision.ALLOW_ALWAYS, Decision.ALLOW_ONCE)) {
                var longTerm = true
                Fixture(ApprovalPolicy(allowRootLongTerm = { longTerm }, mode = { ApprovalMode.STRICT })).use { f ->
                    val running = f.claim(f.ready())
                    val id = running.record.callId; val attempt = running.ticket!!.attemptId
                    val ask = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(id, attempt, risk)).record.pending!!
                    val approved = assertIs<Mutation.Applied>(f.ledger.decideApproval(id, ask.id, decision)).record
                    longTerm = false
                    val consumed = f.ledger.checkRiskApproval(id, attempt, ask.id)
                    if (risk == Risk.ROOT && decision != Decision.ALLOW_ONCE)
                        assertEquals("ROOT long-term grants disabled", assertIs<Mutation.Blocked>(consumed).reason)
                    else assertIs<Mutation.AlreadyApplied>(consumed)
                    assertEquals(approved, f.ledger.get(id))
                }
            }
        }
    }

    @Test fun reachedRiskRechecksDefinitionPolicyAndEachDecisionInsteadOfWatermark(): Unit {
        var denied = false
        Fixture(ApprovalPolicy(denied = { denied }, mode = { ApprovalMode.STRICT })).use { f ->
            val d = definition(Risk.WRITE)
            val running = f.claim(f.ready(f.input(d)))
            val id = running.record.callId; val attempt = running.ticket!!.attemptId
            val again = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(id, attempt, Risk.WRITE)).record
            assertEquals(Risk.WRITE, again.effectiveRisk)
            val request = again.pending!!
            f.ledger.decideApproval(id, request.id, Decision.DENY)
            assertIs<Mutation.Blocked>(f.ledger.checkRiskApproval(id, attempt, request.id))
            assertEquals(Risk.WRITE, f.ledger.get(id)!!.effectiveRisk)
            assertIs<Mutation.Conflict>(f.ledger.decideApproval(id, request.id, Decision.ALLOW_ONCE))
            denied = true
            assertIs<Mutation.Blocked>(f.ledger.requestRiskUpgrade(id, attempt, Risk.WRITE))
            denied = false
            // Hot definition update & refresh adopt smoothly; only uninstalling rejects.
            f.gate.beginRefresh(d.toolKey)
            f.gate.install(d.copy(description = "changed"))
            f.gate.uninstall(d.toolKey)
            assertEquals("STALE definition on submitted instance", assertIs<Mutation.Blocked>(f.ledger.requestRiskUpgrade(id, attempt, Risk.WRITE)).reason)
            f.gate.install(d)
            val fresh = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(id, attempt, Risk.WRITE)).record.pending!!
            assertNotEquals(request.id, fresh.id)
            f.ledger.decideApproval(id, fresh.id, Decision.ALLOW_ALWAYS)
            assertIs<Mutation.AlreadyApplied>(f.ledger.checkRiskApproval(id, attempt, fresh.id))
            val allowed = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(id, attempt, Risk.READ)).record
            assertNull(allowed.pending)
            assertEquals(Risk.WRITE, allowed.effectiveRisk)
            denied = true
            assertIs<Mutation.Blocked>(f.ledger.checkRiskApproval(id, attempt, fresh.id))
            assertIs<Mutation.Blocked>(f.ledger.requestRiskUpgrade(id, attempt, Risk.WRITE))
        }
    }

    @Test fun reachedRiskWithAlwaysGrantProceedsWithoutUnknownLock(): Unit = Fixture(ApprovalPolicy(mode = { ApprovalMode.STRICT })).use { f ->
        val d = definition(Risk.WRITE)
        val initial = f.approve(f.prepare(f.input(d)), Decision.ALLOW_ALWAYS)
        val running = f.claim(initial); val id = initial.callId; val attempt = running.ticket!!.attemptId
        val unattended = f.claim(f.ready(f.input(d, unattended = true)))
        val other = f.claim(f.ready(f.input(definition().copy(toolKey = "other/tool", owner = "other"))))
        f.ledger.complete(other.record.callId, other.ticket!!.attemptId, Status.FAILED, "unknown", Effect.UNKNOWN)
        // Prior UNKNOWN no longer forces re-asking when an ALLOW_ALWAYS grant exists.
        val upgraded = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(id, attempt, Risk.WRITE)).record
        assertNull(upgraded.pending)
        assertIs<Mutation.AlreadyApplied>(f.ledger.checkImmediateRiskApproval(id, attempt, Risk.WRITE, ""))
        val unattendedUpgraded = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(unattended.record.callId, unattended.ticket!!.attemptId, Risk.WRITE)).record
        assertNull(unattendedUpgraded.pending)
    }

    @Test fun evidenceArrivingAfterAllowDoesNotLockRuntimeDecision(): Unit = Fixture(ApprovalPolicy(mode = { ApprovalMode.STRICT })).use { f ->
        val running = f.claim(f.ready())
        val id = running.record.callId; val attempt = running.ticket!!.attemptId
        val ask = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(id, attempt, Risk.WRITE)).record.pending!!
        f.ledger.decideApproval(id, ask.id, Decision.ALLOW_ONCE)
        val other = f.claim(f.ready(f.input(definition().copy(toolKey = "other/tool", owner = "other"))))
        f.ledger.complete(other.record.callId, other.ticket!!.attemptId, Status.FAILED, "new evidence", Effect.UNKNOWN)
        assertIs<Mutation.AlreadyApplied>(f.ledger.checkRiskApproval(id, attempt, ask.id))
    }

    @Test fun unconfirmedUnknownDoesNotBlockUnrelatedToolsOrChains(): Unit {
        for (cancel in listOf(false, true)) Fixture().use { f ->
            val a = f.claim(f.ready(f.input(definition(Risk.WRITE))))
            val bDefinition = definition(Risk.WRITE).copy(toolKey = "b/tool", owner = "b")
            val b = f.ready(f.input(bDefinition).copy(stepId = "distinct-step"))
            val runningSibling = f.claim(f.ready(f.input(definition().copy(toolKey = "c/tool", owner = "c"))))
            if (cancel) f.ledger.cancel(a.record.callId) else f.ledger.timeout(a.record.callId)
            val aBefore = f.ledger.get(a.record.callId)!!
            assertNull(aBefore.input.definition!!.exclusiveResource)
            assertFalse(aBefore.restartRequired)
            assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(runningSibling.record.callId,
                runningSibling.ticket!!.attemptId, Risk.READ))
            f.claim(b)
            val unrelated = f.ready(f.input(bDefinition, chain = "unrelated"))
            f.claim(unrelated)
            assertIs<Mutation.Blocked>(f.ledger.resolveRecovery(a.record.callId, RecoveryResolution.VERIFIED_CLEAR))
            f.ledger.recordActualExit(a.record.callId, a.ticket!!.attemptId, "worker exited")
            assertNull(assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(runningSibling.record.callId,
                runningSibling.ticket.attemptId, Risk.WRITE)).record.pending)
        }
    }

    @Test fun coldRecoveryAutoUnlocksBothNonResourceAndResourceTools(): Unit {
        for (resource in listOf(null, "external")) Fixture().use { f ->
            val a = f.claim(f.ready(f.input(definition(Risk.WRITE, resource = resource))))
            f.ledger.cancel(a.record.callId)
            val bDefinition = definition(Risk.WRITE, resource = resource).copy(toolKey = "b/tool", owner = "b")
            val b = f.ready(f.input(bDefinition).copy(stepId = "next"))
            f.reopen()
            assertEquals(Status.CANCELLED, f.ledger.get(a.record.callId)!!.state)
            assertFalse(f.ledger.get(a.record.callId)!!.recoveryPending)
            assertTrue(f.ledger.pendingRecoveries().isEmpty())
            f.claim(b)
            assertEquals(Effect.UNKNOWN, f.ledger.get(a.record.callId)!!.result!!.effect)
        }
    }

    @Test fun coldPendingUpgradeBecomesLostAndAutoRecoversWithoutBlocking(): Unit = Fixture(ApprovalPolicy(mode = { ApprovalMode.STRICT })).use { f ->
        val claimed = f.claim(f.ready(f.input(definition(Risk.WRITE, resource = "screen"))))
        val id = claimed.record.callId
        val attempt = claimed.ticket!!.attemptId
        val pending = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(id, attempt, Risk.ROOT, "root")).record.pending!!
        f.reopen()
        val lost = f.ledger.get(id)!!
        assertEquals(Status.LOST, lost.state)
        assertEquals(Effect.UNKNOWN, lost.result!!.effect)
        assertFalse(lost.recoveryPending)
        assertTrue(f.ledger.pendingRecoveries().isEmpty())
        assertIs<Mutation.Conflict>(f.ledger.decideApproval(id, pending.id, Decision.ALLOW_ONCE))
        val next = f.ready(f.input(definition(Risk.WRITE, resource = "screen")))
        assertIs<Mutation.Applied>(f.ledger.claimExecution(next.callId, next.revision))
    }

    @Test fun resolveRecoveryNeverReleasesLiveInstanceAndPreservesUnknownEffect(): Unit = Fixture().use { f ->
        val running = f.claim(f.ready(f.input(definition(Risk.WRITE))))
        val id = running.record.callId
        f.ledger.timeout(id)
        assertTrue(f.ledger.pendingRecoveries().isEmpty())
        assertIs<Mutation.Blocked>(f.ledger.resolveRecovery(id, RecoveryResolution.VERIFIED_CLEAR))
        f.reopen()
        assertEquals(Status.TIMED_OUT, f.ledger.get(id)!!.state)
        assertEquals(InstanceState.EXIT_CONFIRMED, f.ledger.get(id)!!.instance!!.state)
        assertEquals(Effect.UNKNOWN, f.ledger.get(id)!!.result!!.effect)
        assertIs<Mutation.Applied>(f.ledger.resolveRecovery(id, RecoveryResolution.VERIFIED_CLEAR))
        assertEquals(Effect.UNKNOWN, f.ledger.get(id)!!.result!!.effect)
    }

    @Test fun unrelatedUnknownDoesNotForceReaskOrBlockWrites(): Unit = Fixture(ApprovalPolicy(mode = { ApprovalMode.STRICT })).use { f ->
        val d = definition()
        val running = f.claim(f.ready(f.input(d)))
        val id = running.record.callId
        val pending = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(id, running.ticket!!.attemptId, Risk.WRITE)).record.pending!!
        val otherDefinition = definition().copy(toolKey = "other/tool", owner = "other")
        val other = f.claim(f.ready(f.input(otherDefinition, args = "{\"different\":true}")))
        f.ledger.complete(other.record.callId, other.ticket!!.attemptId, Status.FAILED, "unknown", Effect.UNKNOWN)
        val approved = assertIs<Mutation.Applied>(f.ledger.decideApproval(id, pending.id, Decision.ALLOW_ONCE)).record
        assertEquals(Risk.WRITE, approved.effectiveRisk)
        assertNull(approved.pending)
        f.ledger.complete(id, running.ticket.attemptId, Status.SUCCEEDED, "done", Effect.NONE)
        // First-party READ retry proceeds directly without UNKNOWN lock.
        val retry = f.prepare(f.input(otherDefinition, args = "{\"different\":true}"))
        assertEquals(Status.READY, retry.state)
        assertNull(retry.pending)
    }

    @Test fun storageFailureDoesNotConsumeResolveRecoveryOrChangeEvidence(): Unit = Fixture().use { f ->
        val running = f.claim(f.ready(f.input(definition(Risk.WRITE))))
        f.reopen()
        val id = running.record.callId
        val before = f.ledger.get(id)!!
        f.store.close()
        var fail = true
        f.store = TestInvocationStore.open(f.directory) {
            if (fail && it == SqliteWriteStage.BEFORE_COMMIT) error("injected")
        }
        f.ledger = InvocationLedger(f.store, f.gate, ArgumentsValidator { _, _ -> true })
        f.ledger.recoverColdStart("epoch-3")
        assertIs<Mutation.StorageFailure>(f.ledger.resolveRecovery(id, RecoveryResolution.VERIFIED_CLEAR))
        assertEquals(before, f.ledger.get(id))
        fail = false
        assertIs<Mutation.Applied>(f.ledger.resolveRecovery(id, RecoveryResolution.VERIFIED_CLEAR))
        f.reopen("epoch-4")
        assertEquals(before.result, f.ledger.get(id)!!.result)
        assertEquals(RecoveryResolution.VERIFIED_CLEAR, f.ledger.get(id)!!.isolation!!.resolution)
    }

    @Test fun timeoutAndApprovalRacePersistOneConsistentRisk(): Unit = Fixture(ApprovalPolicy(mode = { ApprovalMode.STRICT })).use { f ->
        val running = f.claim(f.ready())
        val id = running.record.callId
        val pending = assertIs<Mutation.Applied>(f.ledger.requestRiskUpgrade(id, running.ticket!!.attemptId, Risk.WRITE)).record.pending!!
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val approval = pool.submit(Callable { start.await(); f.ledger.decideApproval(id, pending.id, Decision.ALLOW_ONCE) })
            val timeout = pool.submit(Callable { start.await(); f.ledger.timeout(id) })
            start.countDown(); approval.get(); timeout.get()
            val r = f.ledger.get(id)!!
            assertEquals(Status.TIMED_OUT, r.state)
            assertEquals(if (r.effectiveRisk == Risk.WRITE) Effect.UNKNOWN else Effect.NONE, r.result!!.effect)
            assertNull(r.pending)
            assertEquals(InstanceState.UNCONFIRMED, r.instance!!.state)
            assertIs<Mutation.Conflict>(f.ledger.decideApproval(id, pending.id, Decision.ALLOW_ONCE))
        } finally { pool.shutdownNow() }
    }
}
