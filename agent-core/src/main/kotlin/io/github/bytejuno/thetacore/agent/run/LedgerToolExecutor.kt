package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.execution.CatalogProjection
import io.github.bytejuno.thetacore.agent.execution.CatalogTargetResolution
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Trusted host boundary, never a plugin-facing API. submit is non-suspending and called under the
 * SAME DefinitionGate as the ledger claim. It must schedule the frozen ticket, not execute plugin
 * code inline. All outcomes, actual exits, timeouts and risk upgrades go through InvocationLedger.
 * awaitTerminal returns on LOGICAL completion; cancellation does not assert actual worker exit.
 * requestCancel must be non-blocking, must not release leases or invent an exit acknowledgement.
 * A thrown submit may have submitted work: the claimed invocation remains real and uncertain.
 */
interface ToolExecutionBridge {
    /** True when the host bridge already runs beforeToolCall/afterToolCall hooks around tool execution. */
    val handlesToolHooks: Boolean get() = false
    suspend fun beforeSubmit(callId: String) = Unit
    /** Wait for a host slot without claiming execution; false retains the explicit pause. */
    suspend fun awaitCapacity(callId: String): Boolean = false
    /** Optional host reservation + durable claim + scheduling, all under the shared gate.
     * Null delegates to the default ledger claim path; a non-null result owns submission. */
    fun claimAndSubmit(callId: String, expectedRevision: Long): Mutation? = null
    fun submit(ticket: ExecutionTicket)
    suspend fun awaitTerminal(callId: String)
    fun requestCancel(callId: String)
}
/** Null signals a superseded request; only the current durable record can advance the call. */
fun interface RunApprovals { suspend fun decide(request: ApprovalRequest): Decision? }

data class RunIdentity(val taskChainId: String, val sessionId: String, val runId: String, val unattended: Boolean = false)
open class ToolStepBlocked(message: String) : IllegalStateException(message)
/** Admission was refused before a new claim. Keep a durable pending step for an explicit retry;
 * this grants nothing and never means that already submitted workers have exited. */
class ToolStepPaused internal constructor(message: String) : ToolStepBlocked(message)

/** Owns ordering, not permissions. Every path (including unknown tools and truncation) uses the
 * existing ledger. Host owns cold recovery, installed definitions, and process-wide execution slots.
 */
class LedgerToolExecutor(
    private val ledger: InvocationLedger,
    private val gate: DefinitionGate,
    definitions: List<FrozenDefinition>,
    private val bridge: ToolExecutionBridge,
    private val approvals: RunApprovals = RunApprovals { Decision.DENY },
    private val hooks: AgentRunHooks = AgentRunHooks.NONE,
    private val waitForResources: Boolean = false,
    private val ownerDisplayNames: Map<String, String> = emptyMap(),
) {
    private class CapacityWait : RuntimeException()
    private class ResourceWait(val owners: List<String>) : RuntimeException()

    @Volatile var definitions: List<FrozenDefinition> = frozen(definitions.toList())
        private set
    @Volatile private var byName = this.definitions.associateBy { it.modelName }
    @Volatile var projection: CatalogProjection = CatalogProjection.project(this.definitions, ownerDisplayNames)
        private set
    val exposedModelTools: List<ModelTool> get() = projection.exposedTools
    init { require(byName.size == definitions.size) }

    /** Updates active run definitions at a complete step boundary (e.g. hot-reloaded script tools). */
    fun updateDefinitions(updated: List<FrozenDefinition>) {
        val next = frozen(updated.toList())
        val map = next.associateBy { it.modelName }
        require(map.size == next.size) { "Duplicate model tool names in updated definitions" }
        definitions = next
        byName = map
        projection = CatalogProjection.project(next, ownerDisplayNames)
    }

    fun freeze(identity: RunIdentity) = gate.freezeRun(identity.runId, definitions)

    /** Checkpoints retain full ledger truth, including late-exit evidence and resource isolation. */
    internal fun checkpointRecords(messages: List<Message>): List<InvocationRecord> {
        val records = mutableListOf<InvocationRecord>()
        var bytes = 0L
        messages.forEachIndexed { index, m ->
            val calls = m.parts.filterIsInstance<ContentPart.ToolCall>()
            if (calls.isNotEmpty()) {
                val first = ledger.get(calls.first().binding.callId) ?: throw ToolStepBlocked("Checkpoint missing ledger record")
                val expected = ledger.resultsForStep(first.input.sessionId, first.input.runId, first.input.stepId,
                    calls.map { it.binding.callId }) ?: throw ToolStepBlocked("Incomplete checkpoint step")
                require(HistoryCodec.agreesWithLedger(HistoryCodec.encodeMessage(messages[index + 1]),
                    HistoryCodec.encodeMessage(expected))) { "Checkpoint result disagrees with ledger" }
            }
            for (call in calls) {
                val r = ledger.get(call.binding.callId) ?: throw ToolStepBlocked("Checkpoint missing ledger record")
                require(r.input.binding == BindingValue.copyOf(call.binding) && r.input.argsJson == call.argsJson &&
                    r.input.modelName == call.name) { "Checkpoint source disagrees with ledger" }
                HistoryCodec.writeValue(r, object : java.io.OutputStream() {
                    override fun write(b: Int) { account(1) }
                    override fun write(b: ByteArray, off: Int, len: Int) { account(len) }
                    private fun account(n: Int) {
                        bytes += n
                        if (bytes > MAX_RUNTIME_BATCH_BYTES) throw HistoryViewLimitException()
                    }
                })
                if (records.size >= 4096) throw HistoryViewLimitException()
                records += r
            }
        }
        return records
    }

    internal fun currentCheckpointRecords(saved: List<InvocationRecord>): List<InvocationRecord> = saved.map { old ->
        val current = ledger.get(old.callId) ?: throw ToolStepBlocked("Checkpoint missing ledger record")
        val durable = current.atLedgerPrecision()
        val savedRecord = old.atLedgerPrecision()
        require(durable.input == savedRecord.input) { "Checkpoint invocation changed" }
        // Receipts are immutable evidence, unlike live exit/recovery state. Older lossy history
        // writers omitted approval summaries; never silently acknowledge fabricated empty text.
        require(savedRecord.receipts.all { it in durable.receipts } &&
            (savedRecord.pending == null || savedRecord.pending == durable.pending ||
                durable.receipts.any { it.request == savedRecord.pending })) { "Checkpoint approval evidence changed or incomplete" }
        current
    }

    /** Prior exited UNKNOWN effects do not block continuation; only in-flight / unconfirmed in-process instances do. */
    internal fun localExecutionBlocked(records: List<InvocationRecord>): Boolean = records.any {
        !it.state.terminal || it.instance?.state == InstanceState.UNCONFIRMED || it.recoveryPending ||
            it.receipts.lastOrNull { receipt -> receipt.reason == ApprovalDenialReason.UNATTENDED_UNKNOWN }
                ?.request?.id?.let { denial -> denial != it.acknowledgedUnknownDenial } == true
    }

    /** Ordinary prior-history compaction requires actual exit of in-flight calls, not manual clearance of UNKNOWN effects. */
    internal fun compactionBlocked(records: List<InvocationRecord>): Boolean = localExecutionBlocked(records)

    internal fun checkpointBlocked(records: List<InvocationRecord>): Boolean = localExecutionBlocked(records)

    fun register(identity: RunIdentity, step: String, calls: List<CollectedCall>, cancelled: Boolean,
        reason: NonExecutionReason? = null, admittedToolNames: Set<String> = exposedModelTools.mapTo(linkedSetOf()) { it.name }) {
        val currentProjection = projection
        calls.forEachIndexed { order, call ->
            if (currentProjection.active && !cancelled && call.name == currentProjection.callModelName &&
                call.name in admittedToolNames
            ) {
                when (val resolved = currentProjection.resolveTarget(call.argsJson)) {
                    is CatalogTargetResolution.Matched -> {
                        val targetDef = resolved.definition
                        record(ledger.recordInvocation(InvocationInput(
                            binding = BindingValue.copyOf(call.binding),
                            taskChainId = identity.taskChainId,
                            sessionId = identity.sessionId,
                            runId = identity.runId,
                            stepId = step,
                            callOrder = order,
                            argsJson = call.argsJson,
                            definition = targetDef,
                            unattended = identity.unattended,
                            initialRisk = targetDef.initialRisk,
                            cancelledBeforeExecution = false,
                            modelName = call.name,
                            nonExecutionReason = null,
                            toolAdmissionRejected = false,
                            catalogMetaTool = call.name,
                        )))
                    }
                    is CatalogTargetResolution.Invalid -> recordRejection(identity, step, order, call, resolved.errorJson)
                    is CatalogTargetResolution.NotFound -> recordRejection(identity, step, order, call, resolved.errorJson)
                    is CatalogTargetResolution.Ambiguous -> recordRejection(identity, step, order, call, resolved.errorJson)
                }
            } else {
                val d = byName[call.name]
                record(ledger.recordInvocation(InvocationInput(BindingValue.copyOf(call.binding), identity.taskChainId,
                    identity.sessionId, identity.runId, step, order, call.argsJson, d, identity.unattended,
                    d?.initialRisk ?: Risk.READ,
                    cancelled, call.name, reason,
                    toolAdmissionRejected = !cancelled && d != null && call.name !in admittedToolNames)))
            }
        }
    }

    private fun recordRejection(
        identity: RunIdentity,
        step: String,
        order: Int,
        call: CollectedCall,
        errorJson: String,
    ) {
        record(ledger.recordInvocation(InvocationInput(
            binding = BindingValue.copyOf(call.binding),
            taskChainId = identity.taskChainId,
            sessionId = identity.sessionId,
            runId = identity.runId,
            stepId = step,
            callOrder = order,
            argsJson = call.argsJson,
            definition = null,
            unattended = identity.unattended,
            initialRisk = Risk.READ,
            cancelledBeforeExecution = false,
            modelName = call.name,
            nonExecutionReason = null,
            toolAdmissionRejected = false,
            rejectionDetail = errorJson,
        )))
    }

    suspend fun execute(calls: List<CollectedCall>) {
        val active = mutableListOf<String>()
        val runHooksLocally = hooks !== AgentRunHooks.NONE && !bridge.handlesToolHooks
        val effectiveArgsByCall = mutableMapOf<String, String>()
        suspend fun applyAfterHook(callId: String) {
            if (!runHooksLocally) return
            val completed = ledger.get(callId) ?: return
            val def = completed.input.definition ?: return
            if (completed.state !in setOf(Status.SUCCEEDED, Status.FAILED)) return
            val originalResult = completed.result ?: return
            val current = HookToolResult(
                text = originalResult.text,
                isError = completed.state == Status.FAILED,
                effect = originalResult.effect,
            )
            val identity = RunIdentity(
                completed.input.taskChainId,
                completed.input.sessionId,
                completed.input.runId,
                completed.input.unattended,
            )
            val rewritten = try {
                hooks.afterToolCall(
                    identity = identity,
                    callId = callId,
                    toolKey = def.toolKey,
                    modelToolName = def.modelName,
                    argsJson = effectiveArgsByCall[callId] ?: completed.executionArgs ?: completed.input.argsJson,
                    result = current,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                current
            }
            if (rewritten != current) {
                record(ledger.rewriteHookOutcome(
                    callId,
                    if (rewritten.isError) Status.FAILED else Status.SUCCEEDED,
                    rewritten.text,
                    rewritten.effect,
                ))
            }
        }
        suspend fun await(ids: List<String>) {
            for (id in ids) {
                bridge.awaitTerminal(id)
                if (ledger.get(id)?.state?.terminal != true) throw ToolStepBlocked("Bridge returned before terminal")
                applyAfterHook(id)
            }
        }
        for (call in calls) {
            currentCoroutineContext().ensureActive()
            var r = record(ledger.validateAndPrepare(call.binding.callId))
            var prompts = 0
            suspend fun resolveCurrent() {
                while (r.state == Status.WAITING_APPROVAL) {
                    currentCoroutineContext().ensureActive()
                    // Evidence may change while a human decides. Re-ask the renewed request,
                    // never consume a stale receipt, and stop if the boundary keeps moving.
                    if (++prompts > 8) throw ToolStepBlocked("Approval evidence kept changing")
                    val pending = requireNotNull(r.pending)
                    val decision = approvals.decide(pending)
                    currentCoroutineContext().ensureActive()
                    r = if (decision != null) record(ledger.resolveApproval(r.callId, pending, decision))
                        else requireNotNull(ledger.get(r.callId)).also { check(it.pending?.id != pending.id) }
                }
            }
            resolveCurrent()
            if (r.state == Status.RUNNING || r.state in setOf(Status.SUCCEEDED, Status.FAILED) &&
                r.instance?.state == InstanceState.UNCONFIRMED) {
                // Resume observes the original claim, including normal completion handlers.
                // It must not cancel/re-submit a running sibling or bypass a serial exit barrier.
                if (r.input.definition?.parallelSafe == true) active += r.callId
                else await(listOf(r.callId))
                continue
            }
            if (r.state.terminal) continue
            if (r.state != Status.READY) throw ToolStepBlocked("Approval not resolved")
            val resource = r.input.definition?.exclusiveResource
            if (resource != null) {
                val sharing = active.filter { ledger.get(it)?.input?.definition?.exclusiveResource == resource }
                await(sharing)
                active.removeAll(sharing.toSet())
            }
            if (r.input.definition?.parallelSafe != true) {
                await(active)
                active.clear()
            }
            var rewrittenArgsJson: String? = null
            var shortCircuitResult: HookToolResult? = null
            if (runHooksLocally) {
                val def = r.input.definition
                if (def != null) {
                    val identity = RunIdentity(r.input.taskChainId, r.input.sessionId, r.input.runId, r.input.unattended)
                    val initialArgs = r.executionArgs ?: r.input.argsJson
                    val decision = try {
                        hooks.beforeToolCall(identity, r.callId, def.toolKey, def.modelName, initialArgs)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        ToolHookDecision.Proceed
                    }
                    when (decision) {
                        ToolHookDecision.Proceed -> effectiveArgsByCall[r.callId] = initialArgs
                        is ToolHookDecision.RewriteArgs -> {
                            rewrittenArgsJson = decision.argsJson
                            effectiveArgsByCall[r.callId] = decision.argsJson
                        }
                        is ToolHookDecision.ShortCircuit -> {
                            shortCircuitResult = decision.result
                            effectiveArgsByCall[r.callId] = initialArgs
                        }
                    }
                }
            }
            // A serial invocation is awaited immediately. The ledger still enforces actual-exit
            // barriers, shared resources, definition versions, unknown effects and cold recovery.
            val context = currentCoroutineContext()
            fun admitted(mutation: Mutation): InvocationRecord {
                if (mutation is Mutation.Blocked && mutation.reason in resumableAdmissionReasons) {
                    if (waitForResources && mutation.reason == "Resource occupied or externally isolated") {
                        ledger.resourceOwnersToAwait(r.callId)?.let { owners ->
                            if (owners.any { context[ToolCallAncestry]?.contains(it) == true })
                                throw ToolStepPaused("Exclusive resource held by an ancestor tool call")
                            throw ResourceWait(owners)
                        }
                    }
                    if (waitForResources && mutation.reason == "Execution capacity unavailable") throw CapacityWait()
                    throw ToolStepPaused(mutation.reason)
                }
                return record(mutation)
            }
            var claimed: InvocationRecord
            while (true) {
                bridge.beforeSubmit(r.callId)
                claimed = try { gate.withGate {
                    // Approval/barrier callbacks may cancel and still return normally. Check inside
                    // the scheduling gate, before a durable claim can make this an executed call.
                    context.ensureActive()
                    if (shortCircuitResult != null) {
                        val mutation = ledger.claimExecution(r.callId, r.revision)
                        val next = admitted(mutation)
                        val ticket = (mutation as? Mutation.Applied)?.ticket
                        if (ticket != null) {
                            val res = shortCircuitResult
                            record(ledger.recordOutcome(
                                ticket.callId,
                                ticket.attemptId,
                                if (res.isError) Status.FAILED else Status.SUCCEEDED,
                                res.text,
                                res.effect ?: Effect.NONE,
                            ))
                            record(ledger.recordActualExit(ticket.callId, ticket.attemptId, "Short-circuited by AgentHook"))
                            requireNotNull(ledger.get(ticket.callId))
                        } else next
                    } else {
                        val hosted = bridge.claimAndSubmit(r.callId, r.revision)
                        val mutation = hosted ?: ledger.claimExecution(r.callId, r.revision)
                        val next = admitted(mutation)
                        if (hosted == null) {
                            (mutation as? Mutation.Applied)?.ticket?.let { ticket ->
                                val dispatched = if (rewrittenArgsJson != null) ticket.copy(argsJson = rewrittenArgsJson) else ticket
                                bridge.submit(dispatched)
                            }
                        }
                        next
                    }
                }
                } catch (_: CapacityWait) {
                    if (!bridge.awaitCapacity(r.callId)) throw ToolStepPaused("Execution capacity unavailable")
                    context.ensureActive()
                    r = requireNotNull(ledger.get(r.callId))
                    continue
                } catch (wait: ResourceWait) {
                    for (owner in wait.owners) bridge.awaitTerminal(owner)
                    context.ensureActive()
                    // A bridge may report logical completion without actual exit. Do not spin,
                    // release its lease, or cancel a worker owned by another run.
                    if (wait.owners.any { ledger.get(it)?.instance?.state == InstanceState.UNCONFIRMED })
                        throw ToolStepPaused("Resource occupied or externally isolated")
                    r = requireNotNull(ledger.get(r.callId))
                    continue
                }
                if (claimed.state != Status.WAITING_APPROVAL) break
                r = claimed
                resolveCurrent()
                if (r.state.terminal) { claimed = r; break }
                if (r.state != Status.READY) throw ToolStepBlocked("Approval not resolved")
            }
            if (claimed.state == Status.RUNNING) {
                if (claimed.input.definition?.parallelSafe == true) active += claimed.callId
                else await(listOf(claimed.callId))
            } else if (!claimed.state.terminal) throw ToolStepBlocked("Submission not authorized")
        }
        await(active)
    }

    /** Non-suspending reconciliation, also used from a cancelled coroutine. Already committed
     * outcomes are retained; claimed writes become UNKNOWN, never synthetic NONE. */
    fun cancelRemaining(calls: List<CollectedCall>) {
        var failure: Exception? = null
        for (call in calls) {
            val id = call.binding.callId
            try {
                val before = ledger.get(id) ?: continue
                record(ledger.cancel(id))
                if (before.instance?.state == InstanceState.UNCONFIRMED) bridge.requestCancel(id)
            } catch (e: Exception) { if (failure == null) failure = e }
        }
        failure?.let { throw it }
    }

    fun results(identity: RunIdentity, step: String, calls: List<CollectedCall>): Message =
        ledger.resultsForStep(identity.sessionId, identity.runId, step, calls.map { it.binding.callId })
            ?: throw ToolStepBlocked("Incomplete ledger step; history must remain uncommitted")

    internal fun canRetireChatChain(identity: RunIdentity) = !ledger.hasOutstandingChainRisk(identity.taskChainId)

    fun continuationBlocked(identity: RunIdentity): Boolean = ledger.continuationBlocked(identity.taskChainId)

    fun unresolved(calls: List<CollectedCall>): Boolean = calls.any {
        val r = ledger.get(it.binding.callId) ?: return@any true
        ledger.continuationBlocked(r.input.taskChainId)
    }

    private fun record(mutation: Mutation): InvocationRecord = when (mutation) {
        is Mutation.Applied -> mutation.record
        is Mutation.AlreadyApplied -> mutation.record
        is Mutation.Blocked -> throw ToolStepBlocked(mutation.reason)
        is Mutation.Conflict -> throw ToolStepBlocked(mutation.reason)
        is Mutation.StorageFailure -> throw ToolStepBlocked("Ledger storage failure: ${mutation.reason}")
    }

    private companion object {
        // Re-evaluate the ledger on every explicit continuation. Independent restart causes,
        // unresolved effects and resource isolation can continue refusing admission indefinitely.
        val resumableAdmissionReasons = setOf("Plugin restart required",
            "Task chain awaits unknown instance actual exit", "Step barrier awaits actual exit/submission",
            "Resource occupied or externally isolated", "Execution capacity unavailable")
    }
}
