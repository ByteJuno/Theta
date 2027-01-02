package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.run.ToolCallAncestry

import io.github.bytejuno.thetacore.agent.execution.Schema202012Validator
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.*

/** One host-owned coordinator. Never cold-recovers on service recreation. The composition root
 * must keep this instance for the process lifetime. No model transport, UI or plugin discovery.
 * Persistence runs on IO, outside the budget callbacks/lock; lock order is definition -> budget.
 */
internal class HostToolExecutionService(
    private val budget: PluginExecutionBudget,
    private val owner: CoroutineScope,
    val catalog: FrozenToolCatalog,
    val ledger: InvocationLedger,
    private val validator: Schema202012Validator,
    /** How long a cancelled or timed-out worker may take to exit before the owner needs a restart. */
    private val exitGraceMillis: Long = 2_000,
    /** Test scheduling seam outside the gate; never supplies authorization or executes plugin code. */
    private val afterRuntimeApprovalStart: suspend () -> Unit = {},
    private val invocationClock: InvocationClock = budget,
    val sessionStore: AndroidAgentStore? = null,
    private val runSkills: RunSkillReader? = null,
    private val runModels: io.github.bytejuno.thetacore.provider.RunModelSnapshots? = null,
    /** Total per-tool duration ceiling in ms; return `null` or `<= 0` to disable the hard ceiling. */
    private val totalTimeoutMillis: () -> Long? = { DEFAULT_TOOL_TOTAL_TIMEOUT_MILLIS },
    internal val agentHooks: HostAgentHookRegistry? = null,
) {
    fun bindModels(runId: String, snapshot: io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot) { runModels?.bind(runId, snapshot) }
    fun bindSkills(runId: String, data: PluginPromptData) { runSkills?.bind(runId, data) }
    private val gate get() = catalog.gate
    private val control = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = mutableMapOf<String, PluginInvocation>()
    private val retiringRuns = mutableSetOf<String>()
    private val inputRequests = ToolInputRequests(validator)

    init {
        catalog.onMcpRevoked = { connection ->
            active.forEach { (callId, invocation) ->
                val definition = ledger.get(callId)?.input?.definition
                if (definition?.source == Source.MCP && definition.owner == "mcp/$connection") {
                    invocation.cancel()
                    inputRequests.cancel(callId)
                    wakeApproval(callId)
                }
            }
        }
    }

    fun activeInputs(callIds: Collection<String>): Map<String, ToolInputRequest> = gate.withGate {
        inputRequests.snapshot(callIds.filter {
            active[it]?.terminal?.isCompleted == false && ledger.get(it)?.state == Status.RUNNING
        })
    }

    fun respondInput(sessionId: String, callId: String, requestId: String, answer: JsonObject?): Boolean = gate.withGate {
        val record = ledger.get(callId) ?: return@withGate false
        if (storageFailed || active[callId]?.terminal?.isCompleted != false ||
            record.state != Status.RUNNING || record.input.unattended ||
            record.input.sessionId != sessionId) return@withGate false
        inputRequests.respond(callId, requestId, answer)
    }

    fun activeProgress(callId: String): PluginToolProgress? =
        gate.withGate { active[callId] }?.progress?.value

    fun activeProgressSnapshot(callIds: Collection<String>): Map<String, PluginToolProgress> {
        val pairs = gate.withGate {
            callIds.mapNotNull { id -> active[id]?.let { id to it } }
        }
        return buildMap {
            pairs.forEach { (id, invocation) ->
                invocation.progress.value?.let { put(id, it) }
            }
        }
    }

    /** The history owner has committed or reconciled the pending step. A late return can
     * still need the frozen reader until the last observer records actual exit. */
    fun finishChatRun(runId: String) = gate.withGate {
        if (active.keys.any { ledger.get(it)?.input?.runId == runId }) retiringRuns.add(runId)
        else { retiringRuns.remove(runId); catalog.release(runId); runSkills?.release(runId); runModels?.release(runId) }
        Unit
    }
    private val observations = mutableMapOf<String, Deferred<Unit>>()
    private val logicalResults = mutableMapOf<String, CompletableDeferred<Unit>>()
    // Signals carry no authorization. On wake the coroutine re-reads the durable record under gate.
    private class ApprovalWaiter(var requestId: String, var signal: CompletableDeferred<Unit> = CompletableDeferred())
    private val approvalWaiters = mutableMapOf<String, ApprovalWaiter>()
    private fun wakeApproval(callId: String) { approvalWaiters[callId]?.signal?.complete(Unit) }
    @Volatile private var storageFailed = false
    val submissionsClosed: Boolean get() = storageFailed
    private val storageFailure = CompletableDeferred<Unit>()
    private fun closeSubmissions() = gate.withGate {
        storageFailed = true
        approvalWaiters.keys.forEach { active[it]?.setHumanApprovalWaiting(false) }
        storageFailure.complete(Unit)
        Unit
    }
    private fun observe(mutation: Mutation): Mutation {
        if (mutation is Mutation.StorageFailure) closeSubmissions()
        return mutation
    }

    /** ID-only approval API. The binding is always read from the current durable record. */
    suspend fun decide(callId: String, requestId: String, decision: Decision): Mutation = withContext(Dispatchers.IO) {
        gate.withGate {
            if (storageFailed) return@withGate Mutation.Blocked("Storage failed; submissions closed")
            val record = ledger.get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
            val request = record.pending
            if (request == null || request.id != requestId) Mutation.Conflict("Approval is not current")
            else if (catalog.frozen(record.input.runId) == null) Mutation.Blocked("Run catalog not frozen")
            else if (request.internal && (active[callId]?.actualExited?.isCompleted != false ||
                    approvalWaiters[callId]?.requestId != requestId ||
                    active[callId]?.setHumanApprovalWaiting(true) != true)) Mutation.Conflict("Runtime approval instance is no longer live")
            else observe(ledger.decideApproval(callId, requestId, decision) {
                // Only a final decision reaches this point, after policy and renewal checks.
                active[callId]?.setHumanApprovalWaiting(false) == true
            }).also { mutation ->
                // Only the owner of the replaced ID follows an evidence-driven renewal.
                if (mutation is Mutation.Applied) approvalWaiters[callId]?.takeIf { it.requestId == requestId }?.let { waiter ->
                    mutation.record.pending?.takeIf { it.internal }?.let { waiter.requestId = it.id }
                }
                wakeApproval(callId)
            }
        }
    }
    suspend fun decideRecovery(callId: String, requestId: String, resolution: RecoveryResolution): Mutation =
        withContext(Dispatchers.IO) {
            gate.withGate {
                if (storageFailed) Mutation.Blocked("Storage failed; submissions closed")
                else observe(ledger.decideRecovery(callId, requestId, resolution))
            }
        }

    private suspend fun requestRuntimeApproval(ticket: ExecutionTicket, summary: String, risk: Risk,
        beforeResume: suspend (String) -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            var owned: ApprovalWaiter? = null
            var immediateRisk = risk
            try {
                // Decide the no-wait result in this gate too: it must never inspect/adopt a
                // different request that starts after this gate is released.
                val immediate = gate.withGate {
                    if (storageFailed || approvalWaiters.containsKey(ticket.callId) ||
                        active[ticket.callId]?.terminal?.isCompleted != false) return@withGate false
                    val m = observe(ledger.requestRiskUpgrade(ticket.callId, ticket.attemptId, risk, summary))
                    val r = (m as? Mutation.Applied)?.record ?: return@withGate false
                    val pending = r.pending ?: run { immediateRisk = r.effectiveRisk; return@withGate true }
                    owned = ApprovalWaiter(pending.id).also { approvalWaiters[ticket.callId] = it }
                    if (!active.getValue(ticket.callId).setHumanApprovalWaiting(true)) return@withGate false
                    null
                }
                afterRuntimeApprovalStart()
                if (immediate != null) return@withContext immediate && gate.withGate {
                    if (storageFailed || active[ticket.callId]?.terminal?.isCompleted != false) return@withGate false
                    // A policy ALLOW has no receipt; consume current authorization, not just DB health.
                    observe(ledger.checkImmediateRiskApproval(ticket.callId, ticket.attemptId, immediateRisk, summary)) is Mutation.AlreadyApplied
                }
                val waiter = requireNotNull(owned)
                while (true) {
                    select<Unit> {
                        waiter.signal.onAwait { }
                        storageFailure.onAwait { }
                    }
                    val answer = gate.withGate {
                        val r = ledger.get(ticket.callId)
                        if (approvalWaiters[ticket.callId] !== waiter || storageFailed || r == null ||
                            active[ticket.callId]?.terminal?.isCompleted != false || r.state != Status.RUNNING ||
                            r.instance?.attemptId != ticket.attemptId || r.instance?.state != InstanceState.UNCONFIRMED)
                            return@withGate false
                        if (r.pending != null) {
                            if (r.pending?.id != waiter.requestId) return@withGate false
                        } else {
                            val checked = observe(ledger.checkRiskApproval(ticket.callId, ticket.attemptId, waiter.requestId))
                            val current = when (checked) {
                                is Mutation.Applied -> checked.record
                                is Mutation.AlreadyApplied -> checked.record
                                else -> return@withGate false
                            }
                            val renewed = current.pending ?: return@withGate true
                            waiter.requestId = renewed.id
                            if (!active.getValue(ticket.callId).setHumanApprovalWaiting(true)) return@withGate false
                        }
                        waiter.signal = CompletableDeferred()
                        null
                    }
                    answer?.let { return@withContext it }
                }
                @Suppress("UNREACHABLE_CODE") false
            } finally {
                withContext(NonCancellable) {
                    val resuming = gate.withGate {
                        owned?.let { waiter ->
                            if (approvalWaiters[ticket.callId] !== waiter) return@let null
                            val invocation = active[ticket.callId]
                            invocation?.setHumanApprovalWaiting(false)
                            approvalWaiters.remove(ticket.callId)
                            observe(ledger.withdrawRiskUpgrade(ticket.callId, ticket.attemptId, waiter.requestId))
                            val current = ledger.get(ticket.callId)
                            invocation?.takeIf { !storageFailed && !it.terminal.isCompleted &&
                                current?.state == Status.RUNNING && current.instance?.attemptId == ticket.attemptId }
                        }
                    }
                    if (resuming != null) {
                        try { beforeResume(ticket.callId) }
                        catch (error: Throwable) {
                            resuming.cancelAndAwaitDelivery()
                            throw error
                        }
                    }
                }
            }
        }

    suspend fun prepare(input: InvocationInput): Mutation = withContext(Dispatchers.IO) {
        gate.withGate {
            if (storageFailed) return@withGate Mutation.Blocked("Storage failed; submissions closed")
            if (catalog.frozen(input.runId) == null) return@withGate Mutation.Blocked("Run catalog not frozen")
            val registered = observe(ledger.recordInvocation(input))
            if (registered !is Mutation.Applied && registered !is Mutation.AlreadyApplied) registered
            else observe(ledger.validateAndPrepare(input.binding.callId))
        }
    }

    /** Reserving capacity runs no tool code. Claim must be acknowledged before commit. */
    suspend fun dispatch(callId: String): Mutation = withContext(Dispatchers.IO) { dispatchLocked(callId) }

    private fun dispatchLocked(callId: String, expectedRevision: Long? = null,
        beforeResume: suspend (String) -> Unit = {},
        ancestry: ToolCallAncestry = ToolCallAncestry()): Mutation = gate.withGate {
        if (expectedRevision != null && ledger.get(callId)?.revision != expectedRevision)
            return@withGate Mutation.Conflict("Claim revision changed")

        if (storageFailed) return@withGate Mutation.Blocked("Storage failed; submissions closed")
        val existing = ledger.get(callId) ?: return@withGate Mutation.Conflict("Unknown call")
        if (existing.state != Status.READY) return@withGate Mutation.Conflict("Not READY")
        // Missing process-local run metadata is not evidence of a stale definition. Do not
        // reconstruct aliases from durable records; a trusted caller must explicitly freeze.
        if (catalog.frozen(existing.input.runId) == null) return@withGate Mutation.Blocked("Run catalog not frozen")
        // With a known run directory, persist genuinely stale READY calls as REJECTED.
        val checked = observe(ledger.validateAndPrepare(callId))
        val record = when (checked) {
            is Mutation.Applied -> checked.record
            is Mutation.AlreadyApplied -> checked.record
            else -> return@withGate checked
        }
        if (record.state != Status.READY) return@withGate checked
        val entry = catalog.current(requireNotNull(record.input.definition)) ?: return@withGate Mutation.Blocked("Definition unavailable")
        // A refreshed MCP endpoint or schema cannot inherit a frozen call's approval.
        if (entry.tool is io.github.bytejuno.thetacore.mcp.McpTool &&
            !entry.definition.sameRegistrationAs(requireNotNull(record.input.definition))) {
            return@withGate observe(ledger.rejectUnsubmitted(callId, "MCP tool definition changed"))
        }
        if (entry.failureWindow?.isQuarantined(entry.tool) == true) {
            return@withGate observe(ledger.rejectUnsubmitted(callId, "Plugin tool quarantined after repeated failures"))
        }
        var invocation: PluginInvocation? = null
        val executionDomain = entry.definition.builtinToolKey ?: entry.definition.owner
        val reservation = reserveToolExecution(budget, entry.tool, executionDomain, owner,
            onCancel = { invocation?.cancel() }, onExit = {})
            ?: return@withGate Mutation.Blocked("Execution capacity unavailable")
        val claimed = try {
            observe(ledger.claimExecution(callId, record.revision) { checkNotNull(invocation).timedOutAtCancellation() })
        } catch (error: Throwable) { reservation.abandon(); closeSubmissions(); throw error }
        val ticket = (claimed as? Mutation.Applied)?.ticket
        if (ticket == null) { reservation.abandon(); return@withGate claimed }
        invocation = prepareClaimed(ticket, record, entry, reservation, beforeResume, ancestry)
        invocation.start()
        claimed
    }


    private fun prepareClaimed(ticket: ExecutionTicket, record: InvocationRecord,
        entry: FrozenToolCatalog.Entry, reservation: PluginExecutionBudget.Lease,
        beforeResume: suspend (String) -> Unit, ancestry: ToolCallAncestry): PluginInvocation {
        val executionDomain = entry.definition.builtinToolKey ?: entry.definition.owner
        val executableTool = agentHooks?.wrapTool(entry.tool, entry.definition.toolKey, entry.definition.modelName) ?: entry.tool
        // Child timers expire first, leaving time to collect partial receipts and release leases.
        val delegation = (entry.tool as? HostSubagentRunTool)?.takeIf {
            entry.definition.builtinToolKey == io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY
        }?.limits
        val configured = totalTimeoutMillis()
        val outerLimit = delegation?.let { it.totalMinutes * 60_000L + 30_000L }
        val invocation = PluginInvocation(budget, executionDomain, owner, executableTool,
            Json.parseToJsonElement(ticket.argsJson).jsonObject,
            ToolInvocationRequest(record.input.runId, record.input.sessionId, ticket.callId, record.input.unattended),
            requestApproval = { summary, risk -> requestRuntimeApproval(ticket, summary, Risk.valueOf(risk.name), beforeResume) },
            requestInput = { prompt, schema ->
                val allowed = gate.withGate { !storageFailed && !record.input.unattended &&
                    active[ticket.callId]?.terminal?.isCompleted == false &&
                    ledger.get(ticket.callId)?.state == Status.RUNNING }
                if (allowed) inputRequests.request(ticket.callId, prompt, schema) else null
            },
            totalTimeoutMillis = if (configured == DEFAULT_TOOL_TOTAL_TIMEOUT_MILLIS && outerLimit != null) outerLimit else configured,
            frozenSpec = if (outerLimit == null) entry.spec else entry.spec.copy(timeoutMs = outerLimit), reservation = reservation, unattendedApprovalPolicy = true, clock = invocationClock, ancestry = ancestry,
            beforeExecution = {
                gate.withGate {
                    val failure = ledger.executionAdmissionFailure()
                    failure?.let(::observe)
                    !storageFailed && failure == null && entry.failureWindow?.isQuarantined(entry.tool) != true
                }
            })
        active[ticket.callId] = invocation
        logicalResults[ticket.callId] = CompletableDeferred()
        // Observer lifetime is independent of run cancellation; no plugin callbacks on IO.
        observations[ticket.callId] = control.async { monitor(ticket, invocation, entry) }
        return invocation
    }

    /** AgentRunLoop delegates atomic reservation, claim and submission to this host. */
    fun runBridge(beforeResume: suspend (String) -> Unit = {},
        ancestry: ToolCallAncestry = ToolCallAncestry()): io.github.bytejuno.thetacore.agent.run.ToolExecutionBridge =
        object : io.github.bytejuno.thetacore.agent.run.ToolExecutionBridge {
            override val handlesToolHooks: Boolean get() = agentHooks != null
            override fun claimAndSubmit(callId: String, expectedRevision: Long): Mutation =
                dispatchLocked(callId, expectedRevision, beforeResume, ancestry)
            override suspend fun awaitCapacity(callId: String) = awaitToolCapacity(callId, ledger, budget, owner)
            override fun submit(ticket: ExecutionTicket) { error("Host bridge reserves before claim") }
            override suspend fun awaitTerminal(callId: String) {
                val completion = gate.withGate { logicalResults[callId] }
                if (completion != null) select<Unit> {
                    completion.onAwait { }
                    storageFailure.onAwait { error("Storage failed") }
                }
                val record = requireNotNull(ledger.get(callId))
                check(record.state.terminal)
                if (record.state in setOf(Status.SUCCEEDED, Status.FAILED) ||
                    (record.state == Status.REJECTED && record.instance != null)) awaitObservedExit(callId)
            }
            override fun requestCancel(callId: String) { gate.withGate { active[callId]?.cancel(); wakeApproval(callId) } }
        }

    internal var normalizationCount = 0L
        private set
    /** Monitor-local, released at actual exit; only the detached return's identity is reusable. */
    private class ReturnNormalization {
        var value: PluginInvocationResult? = null
        var entered = false
        var output: NormalizedOutput? = null
    }
    private fun outcome(ticket: ExecutionTicket, value: PluginInvocationResult, entered: Boolean,
        cache: ReturnNormalization): Mutation {
        if (entered && ticket.definition.source == Source.MCP && value.status == PluginInvocationStatus.REJECTED)
            return observe(ledger.recordMcpUnknownTool(ticket.callId, ticket.attemptId))
        val result = value.result
        val effect = if (!entered) Effect.NONE else result?.effect?.let { Effect.valueOf(it.name) }
        val error = value.status != PluginInvocationStatus.SUCCEEDED || result?.isError == true
        val previous = cache.value
        val reusable = previous != null && previous.result === result && previous.status == value.status &&
            previous.message == value.message && cache.entered == entered
        // Repeated observations must reuse an already normalized return: after the first
        // terminal write the preview no longer adds a warning, but its blob route is fixed.
        if (!reusable && result?.structured == null && result?.content.isNullOrEmpty() &&
            ledger.outcomeFitsInline(ticket.callId, ticket.attemptId,
                if (error) Status.FAILED else Status.SUCCEEDED, result?.text ?: value.message.orEmpty(), effect))
            return observe(ledger.recordOutcome(ticket.callId, ticket.attemptId,
                if (error) Status.FAILED else Status.SUCCEEDED, result?.text ?: value.message.orEmpty(), effect))
        val normalized = if (reusable) checkNotNull(cache.output) else {
        val parts = buildList {
            val original = result?.text ?: value.message.orEmpty()
            if (original.isNotEmpty()) add(OutputPart.Text(original))
            result?.content?.forEach { part -> add(when (part) {
                is ToolContent.Text -> OutputPart.Text(part.text)
                is ToolContent.Media -> OutputPart.Media(MediaKind.valueOf(part.kind.name), part.mimeType, part.bytes)
            }) }
        }
        val run = ledger.get(ticket.callId)!!.input.runId
        val retrieval = catalog.frozen(run)?.values?.firstOrNull { it.toolKey == "host/blob_read" }?.modelName
        normalizationCount++
        ToolOutputNormalizer.normalize(parts, result?.structured, error,
            effect, ticket.definition.outputSchema, ArgumentsValidator(validator::validOutput), retrieval).also {
            cache.value = value; cache.entered = entered; cache.output = it
        }
        }
        val status = if (normalized.isError) Status.FAILED else Status.SUCCEEDED
        return observe(ledger.recordToolOutput(ticket.callId, ticket.attemptId, status, normalized, effect))
    }
    /** Never acknowledge exit after an earlier outcome/evidence write was lost. Keeping the
     * durable instance UNCONFIRMED forces cold recovery to preserve the uncertainty. */
    private fun acknowledged(mutation: Mutation): InvocationRecord = when (mutation) {
        is Mutation.Applied -> mutation.record
        is Mutation.AlreadyApplied -> mutation.record
        else -> error("Invocation transition not acknowledged: $mutation")
    }
    private suspend fun monitor(ticket: ExecutionTicket, call: PluginInvocation, entry: FrozenToolCatalog.Entry) {
        val normalization = ReturnNormalization()
        try {
            val logical = call.terminal.await()
            val durable = gate.withGate {
                acknowledged(when (logical.status) {
                    PluginInvocationStatus.CANCELLED -> observe(ledger.cancel(ticket.callId))
                    PluginInvocationStatus.TIMED_OUT -> observe(ledger.timeout(ticket.callId))
                    else -> outcome(ticket, logical, call.bodyEntered, normalization)
                }).also { record ->
                    wakeApproval(ticket.callId)
                    val failureStatus = when {
                        logical.status == PluginInvocationStatus.REJECTED -> PluginInvocationStatus.REJECTED
                        record.state == Status.FAILED -> PluginInvocationStatus.FAILED
                        record.state == Status.TIMED_OUT -> PluginInvocationStatus.TIMED_OUT
                        record.state == Status.SUCCEEDED -> PluginInvocationStatus.SUCCEEDED
                        record.state == Status.CANCELLED -> PluginInvocationStatus.CANCELLED
                        else -> PluginInvocationStatus.REJECTED
                    }
                    entry.failureWindow?.record(entry.tool, failureStatus)
                }
            }
            gate.withGate { logicalResults[ticket.callId] }?.complete(Unit)
            coroutineScope {
                // A cooperative worker needs a moment to unwind after cancellation; only an exit
                // that stays unconfirmed past the grace period stops the execution domain.
                // Cancelled and timed-out calls release this restriction only on actual exit.
                // The ledger owns one restriction per attempt, not a blanket plugin reset.
                // Cancellation may have won durably before this observer records SDK success.
                val restartWatch = if (durable.state in setOf(Status.CANCELLED, Status.TIMED_OUT)) launch {
                    delay(exitGraceMillis)
                    gate.withGate {
                        if (!call.actualExited.isCompleted)
                            acknowledged(observe(ledger.markRestartRequired(ticket.callId, ticket.attemptId,
                                untilActualExit = true)))
                    }
                } else null
                val returned = select<PluginInvocationResult?> {
                    call.returnReported.onAwait { it }
                    call.actualExited.onAwait { call.returnEvidence }
                }
                if (returned != null) gate.withGate { acknowledged(outcome(ticket, returned, call.bodyEntered, normalization)) }
                call.actualExited.await()
                restartWatch?.cancel()
                gate.withGate {
                    call.returnEvidence?.let { acknowledged(outcome(ticket, it, call.bodyEntered, normalization)) }
                    acknowledged(observe(ledger.recordActualExit(ticket.callId, ticket.attemptId, "Shared execution budget confirmed worker and cancellation handlers exited")))
                    active.remove(ticket.callId)
                    val runId = durable.input.runId
                    if (runId in retiringRuns) finishChatRun(runId)
                    // A failed monitor keeps its entries so waiters still see the failure.
                    observations.remove(ticket.callId)
                    logicalResults.remove(ticket.callId)
                }
            }
        } catch (error: Throwable) {
            closeSubmissions()
            gate.withGate { logicalResults[ticket.callId] }?.completeExceptionally(error)
            throw error
        }
    }
    suspend fun cancel(callId: String): Mutation = withContext(Dispatchers.IO) {
        gate.withGate {
            active[callId]?.cancel()
            val mutation = observe(ledger.cancel(callId))
            wakeApproval(callId)
            mutation
        }
    }
    suspend fun awaitObservedExit(callId: String) { gate.withGate { observations[callId] }?.await() }

    /** Receives the fully consumed protocol reducer, not an optimistic Finished event.
     * emptyArguments is eligibility, not approval: preserve raw arguments and let the ledger
     * normalize empty/null to {} only after frozen-schema validation; never gate on complete alone.
     * Unknown names are registered as terminal rejections without a fabricated definition;
     * they retain their original binding/order and do not prevent other calls from executing.
     * A null admission result retains the registered step. An explicit retry of the same bindings
     * rechecks live guards; actual exit can release timeout/cancellation restrictions, while
     * independent restart causes still pause. AgentRunLoop uses runBridge with durable history.
     */
    suspend fun executeStep(reducer: ModelEventReducer, taskChain: String, session: String, run: String,
        step: String, unattended: Boolean = false): io.github.bytejuno.thetacore.agent.protocol.Message? = withContext(Dispatchers.IO) {
        reducer.endOfInput()
        val disposition = reducer.historyDisposition()
        if (disposition == HistoryDisposition.DISCARD) return@withContext null
        val calls = if (disposition == HistoryDisposition.NEEDS_CANCELLED_NONE_RESULTS) reducer.calls() else reducer.toolCandidates()
        if (calls.isEmpty()) return@withContext null
        // Unknown-tool rejections are permanent, so they need an actual catalog to be judged against.
        val frozen = catalog.frozen(run) ?: error("Run catalog not frozen: $run; step not submitted")
        val inputs = calls.mapIndexed { index, call ->
            val definition = frozen[call.name]
            InvocationInput(
                io.github.bytejuno.thetacore.agent.ledger.BindingValue.copyOf(call.binding), taskChain, session, run, step, index,
                call.argsJson, definition, unattended, definition?.initialRisk ?: Risk.READ,
                disposition == HistoryDisposition.NEEDS_CANCELLED_NONE_RESULTS, call.name)
        }
        // Entire step is registered before any dispatch, so partial storage failure cannot execute it.
        val registered = gate.withGate {
            if (storageFailed) false else inputs.all {
                val m = observe(ledger.recordInvocation(it))
                m is Mutation.Applied || m is Mutation.AlreadyApplied
            }
        }
        if (!registered) return@withContext null
        val pending = mutableListOf<String>()
        suspend fun awaitHealthy(completion: Deferred<Unit>?): Boolean {
            if (storageFailed) return false
            if (completion == null) return true
            return select {
                storageFailure.onAwait { false }
                completion.onAwait { !storageFailed }
            }
        }
        suspend fun observePending(id: String): Boolean {
            if (!awaitHealthy(gate.withGate { logicalResults[id] })) return false
            // Logical timeout/cancellation is not actual exit. Never wait indefinitely for it;
            // subsequent claims still enforce leases, isolation and actual-exit barriers.
            return ledger.get(id)?.state !in setOf(Status.SUCCEEDED, Status.FAILED) ||
                awaitHealthy(gate.withGate { observations[id] })
        }
        suspend fun drain(): Boolean {
            for (id in pending) if (!observePending(id)) return false
            pending.clear()
            return !storageFailed
        }
        suspend fun awaitAdmissionProgress(blocked: Mutation.Blocked, input: InvocationInput): Boolean {
            // Only current-batch leases can be relieved here. Other guards pause without waiting
            // on unrelated work; restart restrictions may clear on actual exit, so a later explicit
            // continuation must recheck admission rather than classifying them as permanent.
            val candidates = when (blocked.reason) {
                "Execution capacity unavailable" -> pending.toList()
                "Resource occupied or externally isolated" -> pending.filter {
                    ledger.get(it)?.input?.definition?.exclusiveResource == input.definition?.exclusiveResource
                }
                "Step barrier awaits actual exit/submission" -> pending.toList()
                else -> emptyList()
            }
            if (candidates.isEmpty()) return false
            return coroutineScope {
                val waits = candidates.associateWith { id -> async { observePending(id) } }
                try {
                    val completed = select<Pair<String, Boolean>> {
                        waits.forEach { (id, wait) -> wait.onAwait { id to it } }
                    }
                    pending.remove(completed.first)
                    completed.second && !storageFailed
                } finally { waits.values.forEach { it.cancel() } }
            }
        }
        for (input in inputs) {
            val id = input.binding.callId
            // Validation and approval remain ordered; only submitted tool bodies overlap.
            val prepared = gate.withGate { observe(ledger.validateAndPrepare(id)) }
            val record = when (prepared) { is Mutation.Applied -> prepared.record; is Mutation.AlreadyApplied -> prepared.record; else -> return@withContext null }
            if (record.state == Status.READY) {
                val parallel = input.definition?.parallelSafe == true
                if (!parallel && !drain()) return@withContext null
                var dispatched = dispatch(id)
                // Retry admission, never execution, after a relevant current-batch lease
                // progresses. A free slot need not wait for unrelated slower siblings.
                while (dispatched is Mutation.Blocked && pending.isNotEmpty()) {
                    if (!awaitAdmissionProgress(dispatched, input)) return@withContext null
                    dispatched = dispatch(id)
                }
                if (dispatched is Mutation.Applied && dispatched.record.state.terminal) continue
                // A call cancelled while queued for admission is finished; its siblings still run.
                if (dispatched is Mutation.Conflict && ledger.get(id)?.state?.terminal == true) continue
                if (dispatched !is Mutation.Applied || dispatched.ticket == null) return@withContext null
                pending += id
                if (!parallel && !drain()) return@withContext null
            } else if (record.state == Status.RUNNING ||
                (record.state in setOf(Status.SUCCEEDED, Status.FAILED) &&
                    record.instance?.state == InstanceState.UNCONFIRMED)) {
                // A resumed step observes its existing claim, including a normal result whose
                // completion handlers have not exited yet; it never submits the claim twice.
                pending += id
                if (input.definition?.parallelSafe != true && !drain()) return@withContext null
            } else if (!record.state.terminal) return@withContext null
        }
        if (!drain()) return@withContext null
        ledger.resultsForStep(session, run, step, inputs.map { it.binding.callId })
    }
}
