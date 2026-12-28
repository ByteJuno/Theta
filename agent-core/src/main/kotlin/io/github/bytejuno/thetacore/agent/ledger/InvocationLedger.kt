package io.github.bytejuno.thetacore.agent.ledger

import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.serialization.json.*
import java.util.UUID

const val CHAT_PLAN_TOOL_KEY = "host/conversation_plan"

/** S2 increment on the merged PR8 protocol baseline; not standalone S2 acceptance.
 * No external-side-effect exactly-once guarantee.
 * Integration seam: restore frozen run catalogs, inject real Schema 2020-12 validation, cold-recover,
 * then under gate.withGate claim and submit the frozen ticket to PluginExecutionBudget/Invocation.
 * A submit failure is NOT proof of no execution: retain UNCONFIRMED unless the bridge has trusted
 * actual-exit evidence. Cancellation hooks must report terminal and actual exit separately.
 * UI, history append transactions and Android durability are not here. The host normalizes
 * output before recordToolOutput; blob publication and durable references commit through the store.
 *
 * One coordinator per host, backed by one exclusive store writer. All state transitions share the
 * definition scheduling gate. No executors, network, UI, or automatic retries live in this core.
 * Startup loads one snapshot; acknowledged writes update a callId index under the same gate.
 * Policy/barrier checks scan in-memory history. Records (including terminal history) are retained
 * indefinitely: grants, task-chain budgets and unknown-effect retry checks depend on them.
 */
class InvocationLedger(
    private val store: InvocationStore, private val gate: DefinitionGate,
    private val validator: ArgumentsValidator, private val policy: ApprovalPolicy = ApprovalPolicy(),
    private val maxClaimsPerTaskChain: Int = Int.MAX_VALUE,
) {
    init { require(maxClaimsPerTaskChain > 0) }
    private val deleteStoredSession = store.bindCoordinator()
    private val recordsById = store.records().associateByTo(linkedMapOf()) { it.callId }
    // Only live host claims supply a deadline check. All cancellation entry points consult it
    // under the definition gate before the first terminal write, even if bridge delivery lags.
    private val cancellationDeadlines = mutableMapOf<String, () -> Boolean>()
    private val deletedSessions = recordsById.values.map { it.input.sessionId }.distinct()
        .filterTo(mutableSetOf(), store::isSessionDeleted)
    // Index only plan IDs by chain. Registration order, not worker completion time, wins.
    private val planCalls = mutableMapOf<Pair<String, String>, MutableList<String>>().apply {
        recordsById.values.forEach { record ->
            if (record.input.definition?.builtinToolKey == CHAT_PLAN_TOOL_KEY && !record.input.unattended)
                getOrPut(record.input.sessionId to record.input.taskChainId) { mutableListOf() }.add(record.callId)
        }
    }
    fun latestChatPlan(sessionId: String, chainId: String): InvocationRecord? = gate.withGate {
        if (sessionId in deletedSessions) return@withGate null
        planCalls[sessionId to chainId]?.asReversed()?.firstNotNullOfOrNull { id ->
            recordsById[id]?.takeIf { it.state == Status.SUCCEEDED && it.result?.effect == Effect.NONE &&
                !it.recoveryPending && !it.restartRequired }?.detached()
        }
    }
    private var blobRoots = BlobReferenceIndex(recordsById.values.filter { it.input.sessionId !in deletedSessions })
    private val stepCalls = StepCallIndex(recordsById.values)
    internal val stepCallVisits get() = stepCalls.callVisits
    internal val blobRootVisits get() = blobRoots.rootVisits
    internal val blobRecordVisits get() = blobRoots.recordVisits
    private var epoch: String? = null
    private var halted = false
    fun get(callId: String): InvocationRecord? = gate.withGate { recordsById[callId]?.detached() }
    /** Detached metadata only; management never deletes or rewrites the audit ledger. */
    fun approvalTools(): List<FrozenDefinition> = gate.withGate {
        all().mapNotNull { it.input.definition }.distinctBy { it.toolKey to it.digest }
    }
    fun permanentGrants(): List<PermanentToolGrant> = gate.withGate {
        all().flatMap { record ->
            val definition = record.input.definition ?: return@flatMap emptyList()
            record.receipts.filter { it.decision == Decision.ALLOW_ALWAYS &&
                it.request.unknownCalls.isEmpty() && policy.grantActive(it) }.map {
                PermanentToolGrant(definition, it.request.risk, it.request.id)
            }
        }
    }
    /** Checked at authorization consumption as well as writes. Cached results remain readable. */
    fun executionAdmissionFailure(): Mutation? = gate.withGate {
        if (halted) return@withGate Mutation.Blocked("Storage acknowledgement uncertain; reopen and cold-recover")
        try { store.checkAdmission(); null }
        catch (e: StoreException) {
            if (e.uncertain) halted = true
            Mutation.StorageFailure(e.message ?: "storage failure", e.uncertain)
        }
    }
    private fun all() = recordsById.values.toList()
    private fun id() = UUID.randomUUID().toString()
    private fun persist(previous: InvocationRecord?, next: InvocationRecord, ticket: ExecutionTicket? = null,
        blobs: List<BlobWrite> = emptyList()): Mutation {
        if (halted) return Mutation.Blocked("Storage acknowledgement uncertain; reopen and cold-recover")
        if (next.input.sessionId in deletedSessions && (previous == null || blobs.isNotEmpty()))
            return Mutation.Blocked("Session has been deleted")
        return try {
            // A deleted history may have no invocation records to load at startup.
            if (previous == null && store.isSessionDeleted(next.input.sessionId))
                return Mutation.Blocked("Session has been deleted")
            val snapshot = next.detached()
            if (blobs.isEmpty()) store.save(snapshot, previous?.revision)
            else store.saveWithBlobs(snapshot, previous?.revision, blobs)
            if (snapshot.input.sessionId !in deletedSessions) blobRoots.replace(previous, snapshot)
            recordsById[next.callId] = snapshot.detached()
            if (previous == null && next.input.definition?.builtinToolKey == CHAT_PLAN_TOOL_KEY && !next.input.unattended) {
                planCalls.getOrPut(next.input.sessionId to next.input.taskChainId) { mutableListOf() }.add(next.callId)
            }
            if (snapshot.state.terminal) cancellationDeadlines.remove(next.callId)
            if (previous == null) stepCalls.add(snapshot, recordsById)
            Mutation.Applied(next.detached(), ticket)
        } catch (e: StoreException) {
            if (e.uncertain) halted = true
            Mutation.StorageFailure(e.message ?: "storage failure", e.uncertain)
        }
    }
    private fun update(r: InvocationRecord, next: InvocationRecord, ticket: ExecutionTicket? = null) =
        persist(r, next.copy(revision = r.revision + 1), ticket)

    fun recordInvocation(input: InvocationInput): Mutation =
        recordInvocation(input, input.nonExecutionReason?.message ?: "Truncated model turn: not executed")

    /** Only for missing registrations in a durable pending step; existing ledger truth wins. */
    internal fun recordUnsubmittedRecovery(input: InvocationInput): Mutation {
        require(input.cancelledBeforeExecution && input.definition == null)
        return recordInvocation(input, "Process interrupted before tool submission: not executed")
    }

    private fun recordInvocation(input: InvocationInput, cancelledText: String): Mutation = gate.withGate {
        if (input.sessionId in deletedSessions) return@withGate Mutation.Blocked("Session has been deleted")
        val old = get(input.binding.callId)
        if (old != null) return@withGate if (old.input == input) Mutation.AlreadyApplied(old) else Mutation.Conflict("Immutable binding differs")
        val step = all().filter { sameStep(it.input, input) }
        if (input.callOrder != step.size)
            return@withGate Mutation.Conflict("Register calls in contiguous assistant order")
        val record = InvocationRecord(2, 1, input, input.definition?.digest, Status.RECEIVED, input.initialRisk,
            null, null, emptyList(), null, null, emptyList(), null, false, false)
        // Unknown calls are terminal in their first durable write: they can never be claimed,
        // including after a crash before the rest of the step was registered.
        persist(null, when {
            input.toolAdmissionRejected -> terminal(record, Status.REJECTED, null, "Tool unavailable for this model request: ${input.modelName}")
            input.cancelledBeforeExecution -> terminal(record, Status.CANCELLED, null, cancelledText)
            input.definition == null -> terminal(record, Status.REJECTED, null, input.rejectionDetail ?: "Unknown tool: ${input.modelName}")
            else -> record
        })
    }

    private fun sameStep(a: InvocationInput, b: InvocationInput) =
        a.sessionId == b.sessionId && a.runId == b.runId && a.stepId == b.stepId
    private fun prior(r: InvocationRecord) = all().filter { sameStep(it.input, r.input) && it.input.callOrder < r.input.callOrder }
    private fun definitionCheck(r: InvocationRecord): Mutation? = when (gate.check(r.input)) {
        DefinitionState.CURRENT, DefinitionState.REFRESH_PENDING -> null
        DefinitionState.STALE -> if (r.instance == null) update(r, terminal(r, Status.REJECTED, null, "STALE definition"))
            else Mutation.Blocked("STALE definition on submitted instance")
    }
    /** Chain-local pause, independent of step, owner, parallelSafe and resource declarations. */
    private fun chainBarrier(r: InvocationRecord, internal: Boolean = false): Mutation.Blocked? {
        val others = all().filter { it.callId != r.callId && it.input.taskChainId == r.input.taskChainId }
        return when {
            others.any { it.recoveryPending } -> Mutation.Blocked("Task chain awaits explicit cold-recovery decision")
            else -> null
        }
    }
    private fun unknown(r: InvocationRecord, risk: Risk = r.effectiveRisk): List<String> = emptyList()
    private fun unknownDenial(r: InvocationRecord) = r.receipts.lastOrNull {
        it.reason == ApprovalDenialReason.UNATTENDED_UNKNOWN
    }?.request?.id
    private fun denialPending(r: InvocationRecord) = unknownDenial(r)?.let { it != r.acknowledgedUnknownDenial } == true

    /** Consult the entire chain, including checkpoint ancestors. Prior UNKNOWN effects do not lock continuation. */
    fun continuationBlocked(taskChainId: String): Boolean = gate.withGate {
        executionAdmissionFailure() != null || epoch == null || all().any { r ->
            r.input.taskChainId == taskChainId && (r.recoveryPending || denialPending(r))
        }
    }

    /** Prior UNKNOWN effects do not prevent retiring a completed chat turn's task chain. */
    internal fun hasOutstandingChainRisk(taskChainId: String): Boolean = continuationBlocked(taskChainId)

    /** Denial-time evidence, never recomputed from later siblings. An internal denial does not
     * undo the enclosing READ's execution or replace its eventual terminal result. */
    fun rejectedUnknownUnattended(callId: String): Boolean = gate.withGate {
        val r = get(callId) ?: return@withGate false
        r.input.unattended && r.receipts.any {
            it.decision == Decision.DENY && it.reason == ApprovalDenialReason.UNATTENDED_UNKNOWN
        }
    }

    private fun denied(r: InvocationRecord, risk: Risk, internal: Boolean, summary: String = ""): InvocationRecord {
        val request = request(r, risk, internal, summary)
        val reason = if (policy.isDenied(r.input)) ApprovalDenialReason.POLICY
            else if (r.input.unattended && request.unknownCalls.isNotEmpty()) ApprovalDenialReason.UNATTENDED_UNKNOWN
            else ApprovalDenialReason.UNATTENDED_APPROVAL
        return r.copy(receipts = r.receipts + ApprovalReceipt(request, Decision.DENY, reason))
    }

    /** Persist refusal before returning false through the bridge. Applied/no-pending means ALLOW
     * to that bridge, so a successful refusal write must still return Blocked. */
    private fun denyInternal(r: InvocationRecord, risk: Risk, summary: String, reason: String): Mutation =
        when (val saved = update(r, denied(r, risk, true, summary))) {
            is Mutation.Applied -> Mutation.Blocked(reason)
            else -> saved
        }

    private fun request(r: InvocationRecord, risk: Risk, internal: Boolean, summary: String = ""): ApprovalRequest {
        val definition = requireNotNull(r.input.definition)
        return ApprovalRequest(id(), r.callId, requireNotNull(r.definitionDigest),
            definition.version, definition.generation, risk, unknown(r, risk), internal, summary.take(4096))
    }

    fun validateAndPrepare(callId: String): Mutation = gate.withGate {
        executionAdmissionFailure()?.let { return@withGate it }
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.state == Status.READY) definitionCheck(r)?.let { return@withGate it }
        if (r.state != Status.RECEIVED) return@withGate Mutation.AlreadyApplied(r)
        if (prior(r).any { it.state == Status.RECEIVED || it.state == Status.WAITING_APPROVAL })
            return@withGate Mutation.Blocked("Earlier call approval pending")
        definitionCheck(r)?.let { return@withGate it }
        val args = if (r.input.catalogMetaTool != null) {
            extractCatalogCallArgs(r.input.argsJson)
                ?: return@withGate update(r, terminal(r, Status.REJECTED, null, "Invalid arguments"))
        } else {
            val parsed = try { if (r.input.argsJson.isEmpty()) JsonNull else Json.parseToJsonElement(r.input.argsJson) }
                catch (_: IllegalArgumentException) { return@withGate update(r, terminal(r, Status.REJECTED, null, "Invalid JSON")) }
            if (parsed != JsonNull && parsed !is JsonObject)
                return@withGate update(r, terminal(r, Status.REJECTED, null, "Invalid arguments"))
            if (parsed == JsonNull) "{}" else r.input.argsJson
        }
        if (!validator.valid(requireNotNull(r.input.definition).inputSchema, args))
            return@withGate update(r, terminal(r, Status.REJECTED, null, "Invalid arguments"))
        val prepared = r.copy(executionArgs = args)
        when (policy.evaluate(prepared, prepared.effectiveRisk, unknown(prepared), all())) {
            ApprovalPolicy.Verdict.DENY -> update(r, terminal(denied(prepared, prepared.effectiveRisk, false), Status.REJECTED, null, "Policy denied"))
            ApprovalPolicy.Verdict.ALLOW -> update(r, prepared.copy(state = Status.READY))
            ApprovalPolicy.Verdict.ASK -> update(r, prepared.copy(state = Status.WAITING_APPROVAL,
                pending = request(prepared, prepared.effectiveRisk, false)))
        }
    }

    /** Host decisions supply identifiers, never caller-owned risk/digest/unknown evidence. */
    @JvmOverloads
    fun decideApproval(callId: String, requestId: String, decision: Decision,
        finishRuntimeWait: () -> Boolean = { true }): Mutation = gate.withGate {
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        val pending = r.pending
        if (pending == null || pending.id != requestId) return@withGate Mutation.Conflict("Approval is not current")
        if (r.input.unattended) return@withGate Mutation.Blocked("Unattended approval unavailable")
        resolveApproval(callId, pending, decision, finishRuntimeWait)
    }

    /** The entire stored request must match; a UI-supplied digest/version is not trusted. */
    fun resolveApproval(callId: String, approval: ApprovalRequest, decision: Decision): Mutation =
        resolveApproval(callId, approval, decision) { true }

    private fun resolveApproval(callId: String, approval: ApprovalRequest, decision: Decision,
        finishRuntimeWait: () -> Boolean): Mutation = gate.withGate {
        executionAdmissionFailure()?.let { return@withGate it }
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        r.receipts.find { it.request.id == approval.id }?.let {
            return@withGate if (it.request == approval && it.decision == decision) Mutation.AlreadyApplied(r)
                else Mutation.Conflict("Conflicting repeated approval")
        }
        if (r.state.terminal || r.pending != approval || approval.callId != callId)
            return@withGate Mutation.Conflict("Approval is not current or binding differs")
        if (approval.internal && r.instance?.state != InstanceState.UNCONFIRMED)
            return@withGate Mutation.Conflict("Internal approval instance already exited")
        if (!approval.internal && prior(r).any { it.state == Status.RECEIVED || it.state == Status.WAITING_APPROVAL })
            return@withGate Mutation.Blocked("Earlier call approval pending")
        if (decision == Decision.DENY) {
            // Current-request denial grants nothing and must remain possible during refresh or
            // changed policy/evidence. Internal denial leaves the already-running invocation real.
            if (approval.internal && !finishRuntimeWait()) return@withGate Mutation.Conflict("Runtime approval expired")
            val denied = r.copy(pending = null, receipts = r.receipts + ApprovalReceipt(approval, decision))
            return@withGate update(r, if (approval.internal) denied else terminal(denied, Status.REJECTED, null, "Approval denied"))
        }
        definitionCheck(r)?.let { return@withGate it }
        if (policy.isDenied(r.input)) return@withGate Mutation.Blocked("Deny rule takes priority")
        if (decision in setOf(Decision.ALLOW_SESSION, Decision.ALLOW_ALWAYS) && !policy.permitsLongTerm(approval.risk))
            return@withGate Mutation.Blocked("ROOT long-term grants disabled")
        if (unknown(r, approval.risk) != approval.unknownCalls)
            return@withGate update(r, r.copy(pending = request(r, approval.risk, approval.internal, approval.summary)))
        if (approval.internal && !finishRuntimeWait()) return@withGate Mutation.Conflict("Runtime approval expired")
        val next = r.copy(pending = null, receipts = r.receipts + ApprovalReceipt(approval, decision))
        update(r, next.copy(state = if (approval.internal) Status.RUNNING else Status.READY,
            effectiveRisk = maxOf(r.effectiveRisk, approval.risk)))
    }

    /** Ordinary live owners may be awaited. Timed out/cancelled/unknown instances still pause
     * admission until independent actual-exit evidence, never merely logical completion. */
    fun resourceOwnersToAwait(callId: String): List<String>? = gate.withGate {
        val resource = get(callId)?.input?.definition?.exclusiveResource ?: return@withGate null
        val owners = all().filter { it.callId != callId && it.input.definition?.exclusiveResource == resource &&
            it.instance?.state == InstanceState.UNCONFIRMED }
        if (owners.isEmpty() || owners.any { it.state !in setOf(Status.RUNNING, Status.SUCCEEDED, Status.FAILED) ||
                it.result?.effect == Effect.UNKNOWN || it.recoveryPending || it.restartRequired }) null
        else owners.map { it.callId }
    }

    fun claimExecution(callId: String, expectedRevision: Long): Mutation = claimExecution(callId, expectedRevision, null)

    fun claimExecution(callId: String, expectedRevision: Long, cancellationTimedOut: (() -> Boolean)?): Mutation = gate.withGate {
        executionAdmissionFailure()?.let { return@withGate it }
        if (halted || epoch == null) return@withGate Mutation.Blocked("Cold recovery required")
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.revision != expectedRevision || r.state != Status.READY || r.instance != null)
            return@withGate Mutation.Conflict("Not a current READY revision")
        chainBarrier(r)?.let { return@withGate it }
        definitionCheck(r)?.let { return@withGate it }
        if (policy.isDenied(r.input)) return@withGate update(r, terminal(r, Status.REJECTED, null, "Policy denied before claim"))
        val unknown = unknown(r)
        val accepted = r.receipts.any { it.decision != Decision.DENY && policy.grantActive(it) && !it.request.internal &&
            (it.decision == Decision.ALLOW_ONCE || policy.permitsLongTerm(r.effectiveRisk)) &&
            it.request.risk >= r.effectiveRisk && it.request.unknownCalls == unknown }
        if (!accepted && policy.evaluate(r, r.effectiveRisk, unknown, all()) != ApprovalPolicy.Verdict.ALLOW) {
            if (r.input.unattended) return@withGate update(r, terminal(denied(r, r.effectiveRisk, false), Status.REJECTED, null, "Unattended approval unavailable"))
            return@withGate update(r, r.copy(state = Status.WAITING_APPROVAL, pending = request(r, r.effectiveRisk, false)))
        }
        val records = all()
        if (records.count { it.input.taskChainId == r.input.taskChainId && it.instance != null } >= maxClaimsPerTaskChain)
            return@withGate Mutation.Blocked("Task-chain claim budget exhausted")
        val d = requireNotNull(r.input.definition)
        if (records.any { it.blocksRestartOf(d) })
            return@withGate Mutation.Blocked("Plugin restart required")
        // Enforce live in-process exclusiveResource lease until actual exit or host restart.
        if (d.exclusiveResource != null && records.any {
                it.input.definition?.exclusiveResource == d.exclusiveResource &&
                    it.instance?.state == InstanceState.UNCONFIRMED
            }) return@withGate Mutation.Blocked("Resource occupied or externally isolated")
        if (prior(r).any {
                !it.state.terminal && it.instance == null ||
                    ((!d.parallelSafe || it.input.definition?.parallelSafe != true) && it.instance?.state == InstanceState.UNCONFIRMED)
            }) return@withGate Mutation.Blocked("Step barrier awaits actual exit/submission")
        val effectiveDef = gate.currentDefinition(d.toolKey) ?: d
        val instance = ExecutionInstance(id(), epoch!!, InstanceState.UNCONFIRMED, effectiveDef.builtinToolKey)
        val ticket = ExecutionTicket(r.callId, instance.attemptId, instance.processEpoch, effectiveDef, r.executionArgs!!)
        update(r, r.copy(state = Status.RUNNING, instance = instance), ticket).also { claim ->
            if (claim is Mutation.Applied && cancellationTimedOut != null) cancellationDeadlines[callId] = cancellationTimedOut
        }
    }

    /** Every call is a new authorization, even below the historical risk watermark. Applied with
     * no pending request is the immediate ALLOW outcome, after current checks and durable risk
     * acknowledgement. ASK is identified by its pending ID; resolve it from that ID's receipt,
     * never from effectiveRisk. ALLOW_ONCE on an earlier internal step cannot authorize this one. */
    fun requestRiskUpgrade(callId: String, attemptId: String, risk: Risk, summary: String = ""): Mutation = gate.withGate {
        executionAdmissionFailure()?.let { return@withGate it }
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.state != Status.RUNNING || r.instance?.attemptId != attemptId || r.instance.state != InstanceState.UNCONFIRMED)
            return@withGate Mutation.Conflict("Instance not running")
        if (r.pending != null) return@withGate Mutation.Blocked("Approval already pending")
        definitionCheck(r)?.let { return@withGate it }
        chainBarrier(r, internal = true)?.let { return@withGate it }
        val requestedRisk = maxOf(r.effectiveRisk, risk)
        when (policy.evaluate(r, requestedRisk, unknown(r, requestedRisk), all())) {
            ApprovalPolicy.Verdict.DENY -> denyInternal(r, requestedRisk, summary, "Internal upgrade denied")
            ApprovalPolicy.Verdict.ALLOW -> update(r, r.copy(effectiveRisk = maxOf(r.effectiveRisk, requestedRisk)))
            ApprovalPolicy.Verdict.ASK -> update(r, r.copy(pending = request(r, requestedRisk, true, summary)))
        }
    }

    /** Consume a policy ALLOW, which has no decision receipt. Re-evaluate the risk admitted
     * for this request, not a concurrent request's higher watermark; never adopt its waiter.
     * ASK fails closed here so only a fresh explicit request can own a new prompt. */
    fun checkImmediateRiskApproval(callId: String, attemptId: String, risk: Risk, summary: String): Mutation = gate.withGate {
        executionAdmissionFailure()?.let { return@withGate it }
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.state != Status.RUNNING || r.instance?.attemptId != attemptId || r.instance.state != InstanceState.UNCONFIRMED)
            return@withGate Mutation.Conflict("Instance not running")
        definitionCheck(r)?.let { return@withGate it }
        chainBarrier(r, internal = true)?.let { return@withGate it }
        when (policy.evaluate(r, risk, unknown(r, risk), all())) {
            ApprovalPolicy.Verdict.ALLOW -> Mutation.AlreadyApplied(r)
            ApprovalPolicy.Verdict.DENY -> denyInternal(r, risk, summary, "Internal upgrade denied at consumption")
            ApprovalPolicy.Verdict.ASK -> Mutation.Blocked("Runtime policy changed; request approval again")
        }
    }

    /** Recheck the specific durable decision at the bridge's consumption boundary. A new UNKNOWN
     * set re-arms only this request, while denial, stale definitions and live occupancy fail closed. */
    fun checkRiskApproval(callId: String, attemptId: String, requestId: String): Mutation = gate.withGate {
        executionAdmissionFailure()?.let { return@withGate it }
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.state != Status.RUNNING || r.instance?.attemptId != attemptId || r.instance.state != InstanceState.UNCONFIRMED)
            return@withGate Mutation.Conflict("Instance not running")
        if (r.pending != null) return@withGate Mutation.Conflict("Approval still pending")
        val receipt = r.receipts.singleOrNull { it.request.id == requestId && it.request.internal }
            ?: return@withGate Mutation.Conflict("No decision for this runtime request")
        if (receipt.decision == Decision.DENY) return@withGate Mutation.Blocked("Internal step denied")
        definitionCheck(r)?.let { return@withGate it }
        chainBarrier(r, internal = true)?.let { return@withGate it }
        if (policy.isDenied(r.input)) return@withGate Mutation.Blocked("Deny rule takes priority")
        if (!policy.grantActive(receipt)) return@withGate Mutation.Blocked("Permanent grant revoked")
        if (receipt.decision != Decision.ALLOW_ONCE && !policy.permitsLongTerm(receipt.request.risk))
            return@withGate Mutation.Blocked("ROOT long-term grants disabled")
        if (unknown(r, receipt.request.risk) != receipt.request.unknownCalls) {
            if (r.input.unattended) return@withGate denyInternal(r, receipt.request.risk, receipt.request.summary, "Unattended approval unavailable")
            return@withGate update(r, r.copy(pending = request(r, receipt.request.risk, true, receipt.request.summary)))
        }
        Mutation.AlreadyApplied(r)
    }

    /** A cancelled SDK waiter no longer owns a proposed step. Withdrawal needs no live definition
     * or permission: it can only deny that attempt's current pending upgrade. */
    fun withdrawRiskUpgrade(callId: String, attemptId: String, requestId: String): Mutation = gate.withGate {
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        val pending = r.pending
        if (r.state != Status.RUNNING || r.instance?.attemptId != attemptId ||
            pending?.id != requestId || !pending.internal) return@withGate Mutation.Conflict("Upgrade is not current")
        update(r, r.copy(pending = null, receipts = r.receipts + ApprovalReceipt(pending, Decision.DENY)))
    }

    private fun terminal(r: InvocationRecord, status: Status, explicit: Effect?, text: String): InvocationRecord {
        require(status.terminal)
        val effect = if (r.instance == null || status == Status.REJECTED) Effect.NONE
            else explicit ?: if (r.effectiveRisk == Risk.READ) Effect.NONE
            else if (status == Status.SUCCEEDED) Effect.APPLIED else Effect.UNKNOWN
        // Only new logical terminals receive this warning. Projection/reopen never rewrites
        // persisted results, and late returns remain reconciliation evidence, not messages.
        // Prefix it so the legacy encoder's bounded projection cannot truncate the warning.
        val message = if (effect == Effect.UNKNOWN && !r.state.terminal)
            "Side effects are unknown. The operation may have taken effect; verify the outcome before retrying.\n$text"
        else text
        val result = LogicalResult(status, effect, message, r.effectiveRisk == Risk.READ && effect != Effect.NONE)
        return r.copy(state = status, pending = null, result = result,
            isolation = if (effect == Effect.UNKNOWN) Isolation("Unknown external effect", r.input.definition?.exclusiveResource, null) else r.isolation)
    }
    fun cancel(callId: String): Mutation = finishLocally(callId, Status.CANCELLED)
    fun timeout(callId: String): Mutation = finishLocally(callId, Status.TIMED_OUT)
    /** Host admission rejection. A submitted instance must retain its execution and effect history. */
    fun rejectUnsubmitted(callId: String, reason: String): Mutation = gate.withGate {
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.state.terminal) return@withGate Mutation.AlreadyApplied(r)
        if (r.instance != null) return@withGate Mutation.Conflict("Invocation already submitted")
        update(r, terminal(r, Status.REJECTED, Effect.NONE, reason))
    }
    private fun finishLocally(callId: String, status: Status): Mutation = gate.withGate {
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.state.terminal) return@withGate Mutation.AlreadyApplied(r)
        val outcome = if (status == Status.CANCELLED && cancellationDeadlines[callId]?.invoke() == true) Status.TIMED_OUT else status
        update(r, terminal(r, outcome, null, outcome.name))
    }
    /** Host routing preview under the same definition gate as recording. Reuse terminal's
     * effect/warning semantics without changing history or adding a warning to raw evidence.
     * Bound the raw check first so a huge return is not copied merely to decide its route. */
    fun outcomeFitsInline(callId: String, attemptId: String, status: Status, text: String,
        effect: Effect? = null): Boolean = gate.withGate {
        require(status == Status.SUCCEEDED || status == Status.FAILED)
        val r = requireNotNull(get(callId))
        require(r.instance?.attemptId == attemptId)
        ModelResultText.fits(text) && ModelResultText.fits(terminal(r, status, effect, text).result!!.text)
    }

    /** Return evidence is NOT actual exit: children and cancellation handlers may still run. */
    fun recordMcpUnknownTool(callId: String, attemptId: String): Mutation = gate.withGate {
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        require(r.input.definition?.source == Source.MCP)
        if (r.instance?.attemptId != attemptId) return@withGate Mutation.Conflict("Wrong attempt")
        val text = "MCP tool is unavailable"
        val ended = terminal(r, Status.REJECTED, Effect.NONE, text)
        val evidence = ExitEvidence(attemptId, text, ended.result!!)
        if (evidence in r.evidence) return@withGate Mutation.AlreadyApplied(r)
        update(r, (if (r.state.terminal) r else ended).copy(evidence = r.evidence + evidence))
    }

    fun recordOutcome(callId: String, attemptId: String, status: Status, text: String, effect: Effect? = null): Mutation = gate.withGate {
        require(status == Status.SUCCEEDED || status == Status.FAILED)
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.instance?.attemptId != attemptId) return@withGate Mutation.Conflict("Wrong attempt")
        val outcome = terminal(r, status, effect, text).result!!.copy(text = text)
        val evidence = ExitEvidence(attemptId, text, outcome)
        if (evidence in r.evidence) return@withGate Mutation.AlreadyApplied(r)
        val next = if (r.state.terminal) r else terminal(r, status, effect, text)
        update(r, next.copy(evidence = r.evidence + evidence,
            isolation = if (outcome.effect == Effect.UNKNOWN)
                Isolation("Return evidence reports unknown effect", r.input.definition?.exclusiveResource, null) else next.isolation))
    }

    /** Rewrites a completed outcome after an AgentHook.afterToolCall transformation before history append. */
    fun rewriteHookOutcome(callId: String, status: Status, text: String, effect: Effect? = null): Mutation = gate.withGate {
        require(status == Status.SUCCEEDED || status == Status.FAILED)
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (!r.state.terminal) return@withGate Mutation.Conflict("Invocation is not terminal")
        val resolvedEffect = effect ?: r.result?.effect ?: Effect.NONE
        val updatedResult = LogicalResult(status, resolvedEffect, text, r.effectiveRisk == Risk.READ && resolvedEffect != Effect.NONE)
        update(r, r.copy(state = status, result = updatedResult))
    }

    /** Raw output remains durable even for late returns, without overriding logical terminal state. */
    fun recordToolOutput(callId: String, attemptId: String, status: Status, output: NormalizedOutput,
        effect: Effect?): Mutation = gate.withGate {
        require(status == Status.SUCCEEDED || status == Status.FAILED)
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.instance?.attemptId != attemptId) return@withGate Mutation.Conflict("Wrong attempt")
        val ended = terminal(r, status, effect, output.text)
        // The normalized text already fits before the terminal warning is added. If it
        // no longer fits, keep the warning prefix, preserved media placeholders and retrieval suffix.
        val outcome = ended.result!!.let { result ->
            val budget = ModelResultText.budgetFor(status, result.effect)
            val boundedText = if (output.rebindWithPrefix != null && result.text.endsWith(output.text) &&
                result.text != output.text && ModelResultText.encodedBytes(result.text, budget) < 0) {
                output.rebindWithPrefix.invoke(result.text.removeSuffix(output.text), status, result.effect)
            } else {
                ModelResultText.bound(result.text, output.truncationNotice, status, result.effect)
            }
            result.copy(output = output.stored, text = boundedText)
        }
        val evidence = ExitEvidence(attemptId, output.text, outcome.copy(text = output.text))
        if (evidence in r.evidence) return@withGate Mutation.AlreadyApplied(r)
        val next = if (r.state.terminal) r else ended.copy(result = outcome)
        persist(r, next.copy(revision = r.revision + 1, evidence = r.evidence + evidence,
            isolation = if (outcome.effect == Effect.UNKNOWN)
                Isolation("Return evidence reports unknown effect", r.input.definition?.exclusiveResource, null) else next.isolation),
            blobs = output.writes)
    }

    /** Shared protocol references include legacy chat image IDs without weakening ledger BlobRef identity. */
    fun readSharedContent(id: String, offset: Long, limit: Int = 8192): Pair<io.github.bytejuno.thetacore.agent.protocol.BlobRef, ByteArray> = gate.withGate {
        if (id.matches(Regex("[0-9a-f]{64}"))) {
            val (ref, bytes) = readSharedBlob(id, offset, limit)
            return@withGate io.github.bytejuno.thetacore.agent.protocol.blobRef(ref.id, ref.mimeType, ref.sizeBytes) to bytes
        }
        val (ref, bytes) = readSharedUserImage(id)
            ?: throw BlobReadException("Result content is unavailable: missing or corrupt.")
        if (offset !in 0..ref.sizeBytes || limit !in 1..8192)
            throw BlobReadException("Invalid result range: offset must be within the content and limit must be 1..8192 bytes.")
        ref to bytes.copyOfRange(offset.toInt(), minOf(ref.sizeBytes, offset + limit).toInt())
    }

    /** One bounded full-image verification per SDK open, instead of rereading it for every 8 KiB chunk. */
    fun readSharedUserImage(id: String): Pair<io.github.bytejuno.thetacore.agent.protocol.BlobRef, ByteArray>? = gate.withGate {
        if (id.matches(Regex("[0-9a-f]{64}"))) return@withGate null
        if (halted) throw BlobReadException("Result storage must be reopened before reading.")
        try {
            store.checkAdmission()
            store.readUserImageBlob(id)
        } catch (error: StoreException) { throw BlobReadException("Result content is unavailable: missing or corrupt.") }
    }

    /** Session-agnostic ledger BlobStore retrieval across all live sessions, subagents, and plugins. */
    fun readSharedBlob(id: String, offset: Long, limit: Int = 8192): Pair<BlobRef, ByteArray> = gate.withGate {
        readFromMatches(blobRoots.allMatches(id), offset, limit) {
            store.readAnyDocumentBlob(id, offset, limit)
        }
    }

    /** Session-facing retrieval: prefers caller's session and allows cross-session BlobStore sharing. */
    fun readSessionBlob(sessionId: String, id: String, offset: Long, limit: Int = 8192): Pair<BlobRef, ByteArray> = gate.withGate {
        if (sessionId in deletedSessions) throw BlobReadException("Result content is unavailable: missing or corrupt.")
        val sessionMatches = blobRoots.sessionMatches(sessionId, id)
        if (sessionMatches.isNotEmpty()) {
            return@withGate readFromMatches(sessionMatches, offset, limit) { null }
        }
        if (!halted) {
            try {
                store.checkAdmission()
                store.readDocumentBlob(sessionId, id, offset, limit)?.let { return@withGate it }
            } catch (error: BlobReadException) { throw error }
            catch (_: StoreException) { throw BlobReadException("Result content is unavailable: missing or corrupt.") }
        }
        readFromMatches(blobRoots.allMatches(id), offset, limit) {
            store.readAnyDocumentBlob(id, offset, limit)
        }
    }

    private fun readFromMatches(
        matches: Set<BlobRef>,
        offset: Long,
        limit: Int,
        documentLookup: () -> Pair<BlobRef, ByteArray>?,
    ): Pair<BlobRef, ByteArray> {
        if (matches.isEmpty()) {
            if (halted) throw BlobReadException("Result storage must be reopened before reading.")
            try {
                store.checkAdmission()
                documentLookup()?.let { return it }
            } catch (error: BlobReadException) { throw error }
            catch (_: StoreException) { throw BlobReadException("Result content is unavailable: missing or corrupt.") }
            throw BlobReadException("Result content is unavailable: missing or corrupt.")
        }
        if (matches.size != 1) throw BlobReadException("Result content has an ambiguous legacy reference.")
        val ref = matches.single()
        if (offset !in 0..ref.sizeBytes || limit !in 1..8192)
            throw BlobReadException("Invalid result range: offset must be within the content and limit must be 1..8192 bytes.")
        if (halted) throw BlobReadException("Result storage must be reopened before reading.")
        return try { store.checkAdmission(); ref to store.readBlob(ref, offset, limit) }
        catch (_: StoreException) { throw BlobReadException("Result content is unavailable: missing or corrupt.") }
    }

    /** Caller must first stop the session and close its history handles. Safety records remain. */
    fun sessionDeletionBlocked(sessionId: String): Boolean = sessionsDeletionBlocked(setOf(sessionId))
    fun sessionsDeletionBlocked(sessionIds: Set<String>): Boolean = gate.withGate {
        deletionBlocked(sessionIds.flatMapTo(linkedSetOf(), store::delegatedSessions) + sessionIds)
    }
    private fun deletionBlocked(ids: Set<String>) = all().any { it.input.sessionId in ids &&
        (!it.state.terminal || it.instance?.state == InstanceState.UNCONFIRMED || it.recoveryPending || denialPending(it)) }
    fun deleteSession(sessionId: String) = deleteSessions(setOf(sessionId))
    fun deleteSessions(sessionIds: Set<String>) = gate.withGate {
        val roots = sessionIds.toSet()
        require(roots.isNotEmpty() && roots.none { it.isBlank() })
        check(!halted) { "Reopen storage required" }
        val ids = roots.flatMapTo(linkedSetOf(), store::delegatedSessions) + roots
        require(!deletionBlocked(ids)) { "Session has unresolved execution or recovery" }
        try {
            val delete = deleteStoredSession ?: throw StoreException("Session deletion is not supported")
            if (roots.size == 1) delete(roots.single())
            else (delete as? SessionDeletion ?: throw StoreException("Atomic deletion is not supported"))
                .deleteTogether(roots)
            deletedSessions.addAll(ids)
            blobRoots = BlobReferenceIndex(recordsById.values.filter { it.input.sessionId !in deletedSessions })
        } catch (error: StoreException) { if (error.uncertain) halted = true; throw error }
    }

    /** Retrieval is scoped to the frozen run's own results/evidence, never arbitrary store paths. */
    fun readBlob(runId: String, id: String, offset: Long, limit: Int = 8192): Pair<BlobRef, ByteArray> = gate.withGate {
        require(offset >= 0 && limit in 1..8192)
        check(!halted) { "Reopen storage required" }
        val matches = blobRoots.matches(runId, id)
        require(matches.size <= 1) { "Ambiguous legacy blob identity; MIME-specific reference required" }
        val ref = matches.singleOrNull() ?: error("Blob unavailable in this run")
        require(offset <= ref.sizeBytes)
        ref to store.readBlob(ref, offset, limit)
    }

    /** Clear only this attempt's grace-expiry restriction; other attempts and restart causes remain. */
    private fun exited(r: InvocationRecord): InvocationRecord = r.copy(
        instance = requireNotNull(r.instance).copy(state = InstanceState.EXIT_CONFIRMED),
        restartRequired = r.restartRequired && !r.restartRequiredUntilExit,
        restartRequiredUntilExit = false)

    /** Completion is also a trusted actual-exit callback, not merely a cancellation acknowledgement. */
    fun complete(callId: String, attemptId: String, status: Status, text: String, effect: Effect? = null): Mutation = gate.withGate {
        require(status == Status.SUCCEEDED || status == Status.FAILED)
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.instance?.attemptId != attemptId) return@withGate Mutation.Conflict("Wrong attempt")
        val outcome = terminal(r, status, effect, text).result!!.copy(text = text)
        val evidence = ExitEvidence(attemptId, text, outcome)
        if (evidence in r.evidence) {
            return@withGate if (r.instance.state == InstanceState.EXIT_CONFIRMED) Mutation.AlreadyApplied(r)
                else update(r, exited(r))
        }
        val next = if (r.state.terminal) r else terminal(r, status, effect, text)
        update(r, exited(next).copy(
            // A clearance covers only evidence known at the time. New uncertainty invalidates it;
            // identical callback replays return above and do not undo a later clearance.
            isolation = if (outcome.effect == Effect.UNKNOWN)
                Isolation("Late evidence reports unknown effect", r.input.definition?.exclusiveResource, null) else next.isolation,
            evidence = r.evidence + evidence))
    }
    fun recordActualExit(callId: String, attemptId: String, evidence: String): Mutation = gate.withGate {
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.instance?.attemptId != attemptId) return@withGate Mutation.Conflict("Wrong attempt")
        val item = ExitEvidence(attemptId, evidence, null)
        if (item in r.evidence) return@withGate Mutation.AlreadyApplied(r)
        update(r, exited(r).copy(evidence = r.evidence + item))
    }
    fun markRestartRequired(callId: String, attemptId: String, untilActualExit: Boolean = false): Mutation = gate.withGate {
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.instance?.attemptId != attemptId || r.instance.state != InstanceState.UNCONFIRMED)
            return@withGate Mutation.Conflict("No unconfirmed instance")
        if (untilActualExit && r.state !in setOf(Status.CANCELLED, Status.TIMED_OUT))
            return@withGate Mutation.Conflict("No cancelled or timed-out instance")
        // A sticky cause wins regardless of arrival order; a later grace expiry cannot weaken it.
        val releaseOnExit = untilActualExit && (!r.restartRequired || r.restartRequiredUntilExit)
        if (r.restartRequired && r.restartRequiredUntilExit == releaseOnExit) Mutation.AlreadyApplied(r)
        else update(r, r.copy(restartRequired = true, restartRequiredUntilExit = releaseOnExit))
    }
    fun pendingApprovals(): List<ApprovalRequest> = gate.withGate { all().mapNotNull { it.detached().pending } }

    private fun recoveryRequest(r: InvocationRecord): RecoveryRequest? {
        if (!r.state.terminal || r.instance?.state == InstanceState.UNCONFIRMED) return null
        if (!denialPending(r) && !r.recoveryPending) return null
        return RecoveryRequest("recovery:${r.callId}:${r.revision}", r.callId, r.revision)
    }
    fun pendingRecoveries(): List<RecoveryRequest> = gate.withGate { all().mapNotNull(::recoveryRequest) }

    /** CAS against the CURRENT durable evidence, not a caller-supplied record. Reopening does not
     * renew IDs; late evidence does. A decision acknowledges uncertainty, never rewrites effects. */
    fun decideRecovery(callId: String, requestId: String, resolution: RecoveryResolution): Mutation = gate.withGate {
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (recoveryRequest(r)?.id != requestId) return@withGate Mutation.Conflict("Recovery decision is not current")
        if (!denialPending(r) && !r.recoveryPending && r.isolation?.resolution == resolution)
            return@withGate Mutation.Conflict("Recovery decision already recorded")
        resolveRecovery(callId, resolution)
    }

    fun resolveRecovery(callId: String, resolution: RecoveryResolution): Mutation = gate.withGate {
        executionAdmissionFailure()?.let { return@withGate it }
        val r = get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (r.instance?.state == InstanceState.UNCONFIRMED) return@withGate Mutation.Blocked("Actual exit still unconfirmed")
        val isolation = r.isolation
        if (!denialPending(r) && (isolation == null || isolation.resolution == resolution) && !r.recoveryPending)
            Mutation.AlreadyApplied(r)
        else update(r, r.copy(isolation = isolation?.copy(resolution = resolution), recoveryPending = false,
            acknowledgedUnknownDenial = unknownDenial(r)))
    }

    /** Call only on a genuine new host process. Epoch must never be reused. Automatically fills
     * LOST results for unfinished calls and clears stale in-process stuck instance markers so
     * sessions are immediately ready without blocking behind manual recovery confirmation. */
    fun recoverColdStart(newProcessEpoch: String): Mutation = gate.withGate {
        executionAdmissionFailure()?.let { return@withGate it }
        require(newProcessEpoch.isNotBlank())
        if (halted) return@withGate Mutation.Blocked("Reopen storage required")
        if (epoch != null && epoch != newProcessEpoch) return@withGate Mutation.Conflict("Live coordinator cannot change epoch")
        if (epoch == newProcessEpoch) return@withGate Mutation.Blocked("Already recovered")
        val records = all()
        if (records.any { it.instance?.processEpoch == newProcessEpoch }) return@withGate Mutation.Conflict("Process epoch reused")
        var last: Mutation? = null
        for (r in records) {
            if (r.state == Status.RUNNING || r.instance?.state == InstanceState.UNCONFIRMED ||
                r.restartRequired || r.recoveryPending) {
                var next = if (r.state == Status.RUNNING) terminal(r, Status.LOST, null, "Host process lost") else r
                next = next.copy(
                    instance = r.instance?.copy(state = InstanceState.EXIT_CONFIRMED),
                    restartRequired = false,
                    restartRequiredUntilExit = false,
                    recoveryPending = false,
                    isolation = next.isolation?.let {
                        if (it.resolution == null) it.copy(resolution = RecoveryResolution.ACCEPTED_UNCERTAINTY) else it
                    },
                )
                last = update(r, next)
                if (last !is Mutation.Applied) return@withGate last
            }
        }
        epoch = newProcessEpoch
        last ?: Mutation.Blocked("Recovery complete; no records changed")
    }

    /** Pure projection, not an append operation. Caller must freeze/register the entire step first.
     * expectedCallIds is the authoritative ordered assistant-call list, preventing partial batches. */
    fun resultsForStep(sessionId: String, runId: String, stepId: String, expectedCallIds: List<String>): Message? = gate.withGate {
        // Resolve every indexed member to current truth, including unexpected calls and late evidence.
        val records = stepCalls.calls(sessionId, runId, stepId).map { recordsById.getValue(it) }
        if (records.isEmpty() || records.map { it.callId } != expectedCallIds || records.any { !it.state.terminal }) return@withGate null
        message(Role.TOOL, *records.map { r ->
            val result = r.result!!
            val text = ModelResultText.project(result)
            val images = result.output?.media.orEmpty().filter {
                it.mimeType in setOf("image/jpeg", "image/png", "image/webp", "image/gif") &&
                    it.sizeBytes in 1..io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits.BYTES.toLong()
            }.map { io.github.bytejuno.thetacore.agent.protocol.mediaPart(
                io.github.bytejuno.thetacore.agent.protocol.MediaKind.IMAGE,
                io.github.bytejuno.thetacore.agent.protocol.blobRef(it.id, it.mimeType, it.sizeBytes)) }
            toolResultPart(r.callId, listOf(io.github.bytejuno.thetacore.agent.protocol.textPart(text)) + images,
                r.state != Status.SUCCEEDED)
        }.toTypedArray())
    }
}
