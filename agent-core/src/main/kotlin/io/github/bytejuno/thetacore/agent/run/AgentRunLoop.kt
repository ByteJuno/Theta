package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.ComposerFollowUp
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.NonExecutionReason
import io.github.bytejuno.thetacore.agent.ledger.canonical
import io.github.bytejuno.thetacore.agent.ledger.atLedgerPrecision
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.Serializable
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class RunLimits(
    /** Maximum model/tool steps per run; `null` or `<= 0` means unlimited (default). */
    val maxSteps: Int? = null,
    val maxRetries: Int = 12,
    val maxPaused: Int = 3,
    /** Deprecated repeat-call cap; `null` or `<= 0` means disabled (default). */
    val repeatedCalls: Int? = null,
    /** Cumulative scheduled retry delays in this loop, not a timeout on model I/O. */
    val maxRetryWaitMs: Long = 120_000,
) {
    init { require(maxRetries >= 0 && maxPaused >= 0 && maxRetryWaitMs >= 0) }
    internal val hasStepLimit: Boolean get() = maxSteps != null && maxSteps > 0
    internal fun stepLimitReached(steps: Int): Boolean = hasStepLimit && steps >= maxSteps!!
}
enum class RunState { COMPLETED, PAUSED, FAILED }
@Serializable
data class RunResult(val state: RunState, val reason: String, val steps: Int, val retries: Int,
                     val serverExecutionUnknown: Boolean = false)

/** Optional real token-budget seam; null means unknown. Includes system, tools, history AND output
 * reservation. Shrink recovery is accepted only with a strictly smaller, known positive budget.
 * This version never rewrites original history or summarizes inside an active tool loop. */
fun interface RequestBudget {
    fun tokens(request: ChatRequest): Long?
    fun limit(model: String): Long? = null
}

/** One-shot, single-owner run. Only the loop may admit a queued correction at a complete
 * tool boundary. A fresh loop is not a recovery API and must not reset task-chain limits.
 * Explicit persisted context continuations restore task counters before any model submission.
 */
class AgentRunLoop(
    private val identity: RunIdentity,
    target: ModelTarget,
    request: ChatRequest,
    private val history: RunHistory,
    private val tools: LedgerToolExecutor,
    private val journal: RunJournal = MemoryRunJournal(),
    private val recovery: RecoveryStrategy = RecoveryStrategy { _, _, _, _ -> null },
    private val budget: RequestBudget = RequestBudget { null },
    private val limits: RunLimits = RunLimits(),
    private val timeouts: EventTimeouts = EventTimeouts(),
    initialSteps: Int = 0,
    initialRetries: Int = 0,
    private val contextPolicy: ContextPolicy? = null,
    private val requestViewLimit: RequestViewLimit = RequestViewLimit(),
    private val onEvent: (String, ModelEvent) -> Unit = { _, _ -> },
    private val beforeModelSubmit: suspend () -> Unit = {},
    private val reasoningCapabilities: ReasoningCapabilityObserver = ReasoningCapabilityObserver { _, _ -> },
    private val hooks: AgentRunHooks = AgentRunHooks.NONE,
    private val refreshToolsAtStepBoundary: (suspend () -> List<io.github.bytejuno.thetacore.agent.ledger.FrozenDefinition>?)? = null,
    private val onCompactionStatus: ((CompactionStatusRecord) -> Unit)? = null,
    private val steerAtToolBoundary: (suspend ((ComposerFollowUp) -> Boolean) -> Unit)? = null,
) {
    private var target = target.copy()
    private var config = copyRequest(request, emptyList())
    private val started = AtomicBoolean()
    private var steps = initialSteps
    private var retries = initialRetries
    private var retryWaitRemainingMs = limits.maxRetryWaitMs
    private var paused = 0
    private var checkpointRequired = false
    private var contextView: ContextCheckpoint? = null
    private var serverLoopOpen = false
    private var serverUnknown = false
    private var cacheDisabled = false
    private var summaryFailed = false
    private var inputSample: InputSample? = null
    private var proactiveAttempt = false
    private var proactiveDisabled = false
    private var pressure = "other"
    private var persistedPause: String? = null
    private var localMediaFailure: String? = null
    private var activeInputCount = 0
    private var admissionPending = false
    private var accountingActive = false
    private var confirmedGenerationResponse = false
    private var rejectedContextReadmission = false
    private var reasoningRemoved = false
    private var reasoningOutputObserved = false
    private var summarySteps = 0
    // A rolling summary is routine maintenance once a new tool step has durably completed.
    // Keep charging the historical counters and step limit. Credit only one successful
    // advancing view per new tool boundary, never a retry or the same input twice.
    private var rollingCredits = 0
    private var completedToolBoundary = false
    private fun summaryBudgetSpent() = retries - rollingCredits

    private fun persistAccounting() {
        if (accountingActive) (history as? SqliteRunHistory)?.saveAccounting(
            RunAccounting(identity.sessionId, identity.taskChainId, identity.runId, steps, retries, identity.unattended))
    }

    private fun irreducible(source: HistorySnapshot): Boolean {
        val active = source.messages.subList(contextPolicy?.priorMessageCount ?: 0, activeInputCount)
        if (active.any { !ImagePayloadBudget.admitsMessages(listOf(it)) }) return true
        val capacity = budget.limit(config.model) ?: return false
        val base = copyRequest(config, emptyList())
        if ((budget.tokens(base) ?: 0) > capacity) return true
        return source.messages.subList(contextPolicy?.priorMessageCount ?: 0, activeInputCount)
            .asSequence().filter { it.role == Role.USER }.any { (budget.tokens(copyRequest(config, listOf(it))) ?: 0) > capacity }
    }

    // Transient only: durable history and summary input always retain complete tool results.
    private var toolTrimLevel = 0
    private fun toolView(messages: List<Message>, level: Int = toolTrimLevel) = when (level) {
        1 -> trimContextTools(messages, 4096, keepRecent = 2)
        2 -> trimContextTools(messages, 1024, keepRecent = 1)
        3 -> trimContextTools(messages, 512, keepRecent = 0)
        else -> messages
    }

    private fun requestMessages(source: HistorySnapshot): List<Message> {
        val view = contextView
        if (view != null) require(view.matches(source, view.settingsKey)) { "Active context source changed" }
        // Accepted recovery may change output reserve/model; never silently restore omitted raw pairs.
        return toolView(view?.messages(source.messages) ?: source.messages)
    }

    private fun budgetKey(): String {
        val base = listOf(budget.limit(config.model), requestViewLimit, contextPolicy?.summaryModel?.let {
            settingsKey(it.target.id, it.request, it.target.provider.contextConfigurationKey()) + ":" + it.budget.limit(it.request.model) + ":" + it.memoryLimit
        }).joinToString("|")
        return if (contextPolicy?.trimMemoryInRequestView == true) "$base|trim-mem" else base
    }

    private fun restoreContext(source: HistorySnapshot) {
        val disk = history as? SqliteRunHistory
        val barrier = disk?.loadBarrier()
        val saved = disk?.loadCheckpoint()
        // Retained per-chain accounting is authoritative even after another chain or history edit.
        val accounting = disk?.loadAccounting(identity.taskChainId)
        accounting?.let {
            steps = maxOf(steps, it.steps); retries = maxOf(retries, it.retries)
        }
        if (accounting == null && saved?.taskChainId == identity.taskChainId) {
            steps = maxOf(steps, saved.steps); retries = maxOf(retries, saved.retries)
        }
        // Safety is session durable, not a derived context view. Even disabling context policy
        // or changing provider cannot admit a request over unresolved remote execution.
        val reconciled = saved?.let { disk.checkpointReconciled(it) } == true
        if (barrier != null || saved?.serverUnresolved == true && !reconciled) {
            serverUnknown = true
            if (barrier?.taskChainId == identity.taskChainId) {
                steps = maxOf(steps, barrier.steps); retries = maxOf(retries, barrier.retries)
            }
            persistedPause = "Server execution requires reconciliation"
            return
        }
        // A paired history is not proof of actual worker exit. Check live ledger truth even
        // without context policy/checkpoint, and before consuming any explicit admission token.
        val sourceRecords = tools.checkpointRecords(source.messages)
        val localBlocked = tools.localExecutionBlocked(sourceRecords) ||
            saved?.let { tools.localExecutionBlocked(tools.currentCheckpointRecords(it.ledger)) } == true
        if (localBlocked) {
            persistedPause = "Local tool execution or effect requires reconciliation"
            return
        }
        if (saved != null && saved.kind !in setOf("VIEW", "COMPLETE")) {
            val selected = contextPolicy?.let { it.resumeCheckpointId != null || it.readmitBudgetCheckpointId != null } == true
            // A local wait is re-evaluated from live ledger truth. It is not a remote barrier or
            // a consumed model admission; actual exit may resolve it without a new override API.
            val localWaitResolved = saved.pauseClass == "LOCAL_WAIT"
            // A definite budget pause or an unselected summary offer records no uncertain work.
            // Once newer input makes it unselectable (no readmission/continuation can match),
            // it must not lock the session; the ordinary run rechecks budget and compatibility.
            val superseded = !saved.serverUnresolved && saved.sourceRevision < source.revision &&
                (saved.kind == "CONTINUATION" ||
                    (saved.kind == "PAUSED" && (saved.pauseClass == "BUDGET" ||
                        (contextPolicy?.supersedeStaleReview == true && saved.pauseClass == "REVIEW"))))
            if (!selected && !localWaitResolved && !reconciled && !superseded) {
                persistedPause = "Persisted checkpoint requires explicit continuation or user review: ${saved.id}"
                return
            }
        }
        if (reconciled && saved?.pauseClass in setOf("ADMITTED", "SUMMARY_RESERVED", "REVIEW")) admissionPending = true
        val policy = contextPolicy
        if (policy == null) {
            if (hasUnsupportedMedia(target, config.model, source.messages)) {
                localMediaFailure = "Image input disabled for active model"
            }
            return
        }
        require(policy.priorMessageCount <= source.messages.size)
        validateHistorySequence(source.messages.subList(0, policy.priorMessageCount), history !is SqliteRunHistory)
        validateHistorySequence(source.messages.subList(policy.priorMessageCount, source.messages.size), history !is SqliteRunHistory)
        require(policy.resumeCheckpointId == null && policy.readmitBudgetCheckpointId == null || disk != null) { "Continuation requires persistent history" }
        if (disk == null) {
            if (hasUnsupportedMedia(target, config.model, source.messages)) {
                localMediaFailure = "Image input disabled for active model"
            }
            return
        }
        if (policy.readmitBudgetCheckpointId != null) {
            require(saved != null && saved.id == policy.readmitBudgetCheckpointId && saved.kind == "PAUSED" &&
                saved.pauseClass == "BUDGET" && !saved.serverUnresolved)
            require(saved.taskChainId == identity.taskChainId && saved.goal == policy.goal)
            require(saved.catalog == tools.definitions.sortedBy { it.modelName })
            require(matches(saved, source, saved.settingsKey)) { "Budget readmission requires unchanged durable source" }
            val records = tools.currentCheckpointRecords(sourceRecords)
            require(records.map { it.atLedgerPrecision() } == saved.ledger.map { it.atLedgerPrecision() } && !tools.checkpointBlocked(records))
            val existingView = loadReusableView(disk, source, policy, sourceRecords)
            val manual = !identity.unattended && existingView?.isManualViewFor(saved) == true
            if (!manual && saved.budgetKey == budgetKey()) throw UnchangedBudgetReadmissionException()
            val effectiveMessages = existingView?.messages(source.messages) ?: source.messages
            val rejectedReadmit = saved.requiresSmallerRequest()
            if (isDefiniteMediaRejection(source, effectiveMessages, policy, existingView != null, rejectedReadmit)) {
                localMediaFailure = "Image input disabled for active model"
                return
            }
            disk.saveCheckpoint(saved.copy(pauseClass = "ADMITTED", reason = "Budget readmission reserved"))
            admissionPending = true
            // Both a rejected input and an output that exhausted context require a smaller
            // request view before another generation. Keep recognizing persisted checkpoints.
            rejectedContextReadmission = rejectedReadmit && !manual
            contextView = existingView
            return
        }
        if (policy.resumeCheckpointId != null) {
            require(saved != null && saved.id == policy.resumeCheckpointId && saved.kind == "CONTINUATION")
            require(saved.identity() == identity && saved.goal == policy.goal && !saved.serverUnresolved)
            require(saved.catalog == tools.definitions.sortedBy { it.modelName }) { "Checkpoint catalog changed" }
            val key = settingsKey(target.id, config, target.provider.contextConfigurationKey())
            if (saved.settingsKey != key) throw CheckpointSettingsChangedException()
            require(matches(saved, source, key)) { "Stale checkpoint or changed run settings" }
            val records = tools.currentCheckpointRecords(sourceRecords)
            require(records.map { it.atLedgerPrecision() } == saved.ledger.map { it.atLedgerPrecision() } && !tools.checkpointBlocked(records))
            val resumedView = saved.copy(kind = "VIEW", nextRunId = null)
            if (hasUnsupportedMedia(target, config.model, resumedView.messages(source.messages))) {
                localMediaFailure = "Image input disabled for active model"
                return
            }
            // Counter restoration above uses this checkpoint only for legacy sessions.
            // The continuation's initial summary is a stable view; future appends keep it valid.
            contextView = resumedView
            // Consume admission before submission. A crash must not allow the same continuation
            // token to replay work whose response may never have reached history.
            disk.saveCheckpoint(saved.copy(kind = "PAUSED", nextRunId = null, summary = null, pauseClass = "ADMITTED",
                reason = "Continuation admitted; reconcile journal before another attempt"))
            admissionPending = true
        } else {
            val view = loadReusableView(disk, source, policy, sourceRecords)
            if (view != null) {
                contextView = view
            }
            val effectiveMessages = view?.messages(source.messages) ?: source.messages
            if (isDefiniteMediaRejection(source, effectiveMessages, policy, view != null, rejectedReadmission = false)) {
                localMediaFailure = "Image input disabled for active model"
                return
            }
        }
    }

    private fun loadReusableView(
        disk: SqliteRunHistory,
        source: HistorySnapshot,
        policy: ContextPolicy,
        sourceRecords: List<InvocationRecord>,
    ): ContextCheckpoint? {
        val saved = disk.loadCheckpoint()
        val view = disk.loadView() ?: saved?.takeIf { it.kind == "VIEW" } ?: return null
        val manual = saved != null && policy.readmitBudgetCheckpointId == saved.id &&
            !identity.unattended && view.isManualViewFor(saved)
        val maxReusableCount = if (policy.autoCompactActiveRun || manual) source.messages.size else policy.priorMessageCount
        if (view.sourceCount > maxReusableCount ||
            view.catalog != tools.definitions.sortedBy { it.modelName } ||
            !matches(view, source, settingsKey(target.id, config, target.provider.contextConfigurationKey()))
        ) return null
        val records = tools.currentCheckpointRecords(sourceRecords)
        if (tools.compactionBlocked(records)) return null
        val durableRecords = records.map { it.atLedgerPrecision() }.associateBy { it.callId }
        if (view.ledger.any { old -> durableRecords[old.callId] != old.atLedgerPrecision() }) return null
        return view
    }

    private fun isDefiniteMediaRejection(
        source: HistorySnapshot,
        effectiveMessages: List<Message>,
        policy: ContextPolicy,
        hasReusableView: Boolean,
        rejectedReadmission: Boolean,
    ): Boolean {
        val activeMessages = source.messages.subList(policy.priorMessageCount, source.messages.size)
        if (hasUnsupportedMedia(target, config.model, activeMessages)) return true
        if (!hasUnsupportedMedia(target, config.model, effectiveMessages)) return false
        if (hasReusableView || policy.priorMessageCount == 0) return true
        val summaryModel = policy.summaryModel ?: return true
        val priorMessages = source.messages.subList(0, policy.priorMessageCount)
        if (hasUnsupportedMedia(summaryModel.target, summaryModel.request.model, priorMessages)) return true
        if (rejectedReadmission || !requestViewLimit.admits(effectiveMessages)) return false
        val probeReq = copyRequest(config, cachedView(effectiveMessages))
        val estimate = budget.tokens(probeReq)
        val capacity = budget.limit(probeReq.model)
        val exceedsBudget = estimate != null && capacity != null && estimate > capacity
        return !exceedsBudget
    }

    private fun sourceDigestOf(source: HistorySnapshot, count: Int): String =
        (history as? SqliteRunHistory)?.verifiedSourceDigest(source, count)
            ?: sourceDigest(source.messages.subList(0, count))

    private fun matches(checkpoint: ContextCheckpoint, source: HistorySnapshot, key: String): Boolean =
        checkpoint.version == 1 && checkpoint.settingsKey == key && checkpoint.sourceRevision <= source.revision &&
            checkpoint.sourceCount in 0..source.messages.size &&
            (checkpoint.kind == "VIEW" || checkpoint.sourceRevision == source.revision && checkpoint.sourceCount == source.messages.size) &&
            checkpoint.sourceDigest == sourceDigestOf(source, checkpoint.sourceCount)

    private fun recordCompactionStatus(
        status: CompactionStatus,
        reason: String? = null,
        beforeTokens: Long? = null,
        afterTokens: Long? = null,
        summarized: Int = 0,
    ) {
        val record = CompactionStatusRecord(
            status = status,
            reason = reason,
            timestampMs = System.currentTimeMillis(),
            beforeEstimatedTokens = beforeTokens,
            afterEstimatedTokens = afterTokens,
            summarizedMessages = summarized,
        )
        runCatching { (history as? SqliteRunHistory)?.saveCompactionStatus(record) }
        onCompactionStatus?.invoke(record)
    }

    private suspend fun summarize(snapshot: HistorySnapshot, source: List<Message>,
        records: List<InvocationRecord>, reference: String): String? {
        val hookSummary = try {
            hooks.onCompactContext(identity, source, reference, contextPolicy?.goal.orEmpty(), budget.limit(config.model))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (!hookSummary.isNullOrBlank() && isValidSummaryOutput(hookSummary)) return hookSummary
        val model = contextPolicy?.summaryModel ?: return null
        val disk = history as? SqliteRunHistory ?: return null
        return ContextSummarizer(
            model,
            journal,
            timeouts,
            disk::createSummarySpool,
            roleplay = contextPolicy?.roleplay == true,
            truncateOversizedToolResults = true,
        ) {
            if (limits.stepLimitReached(steps) || summaryBudgetSpent() >= limits.maxRetries ||
                (proactiveAttempt && (limits.stepLimitReached(steps + 1) || summaryBudgetSpent() + 2 >= limits.maxRetries))) false
            else {
                beforeModelSubmit()
                currentCoroutineContext().ensureActive()
                check(history.revision() == snapshot.revision) { "History changed during active run" }
                steps++; summarySteps++; retries++
                persistAccounting()
                disk.saveCheckpoint(checkpoint(snapshot, snapshot.messages.size,
                    null, "PAUSED", "Summary attempt reserved; interrupted work requires review", false,
                    tools.currentCheckpointRecords(records))
                    .copy(pauseClass = "SUMMARY_RESERVED"))
                true
            }
        }.compact(source, reference).also { if (it == null) summaryFailed = true }
    }

    private fun checkpoint(source: HistorySnapshot, count: Int, summary: String?, kind: String,
                           reason: String, blocked: Boolean,
                           records: List<InvocationRecord> = tools.checkpointRecords(source.messages)): ContextCheckpoint {
        val policy = requireNotNull(contextPolicy)
        return ContextCheckpoint(id = UUID.randomUUID().toString(), sessionId = identity.sessionId,
            taskChainId = identity.taskChainId, runId = identity.runId,
            nextRunId = if (kind == "CONTINUATION") UUID.randomUUID().toString() else null,
            unattended = identity.unattended, sourceRevision = source.revision, sourceCount = count,
            sourceDigest = sourceDigestOf(source, count), settingsKey = settingsKey(target.id, config, target.provider.contextConfigurationKey()),
            goal = policy.goal, steps = steps, retries = retries, kind = kind, summary = summary,
            reason = reason, serverUnresolved = blocked, ledger = records,
            catalog = tools.definitions.sortedBy { it.modelName }, budgetKey = budgetKey())
    }

    private suspend fun proactiveCompact(source: HistorySnapshot, deep: Boolean): Boolean {
        if (proactiveDisabled || summaryFailed || serverLoopOpen || serverUnknown || admissionPending ||
            limits.stepLimitReached(steps + 1) || summaryBudgetSpent() + 2 >= limits.maxRetries) return false
        val priorAttempts = summarySteps
        proactiveAttempt = true
        try {
            if (compactPrior(source) || compactActiveRun(source, proactive = true, deep = deep)) {
                inputSample = null
                return true
            }
        } catch (failure: UncertainSummaryResponse) {
            if (!failure.discardable || identity.unattended || contextPolicy?.measuredProactive != true) throw failure
        } finally {
            proactiveAttempt = false
        }
        if (summarySteps != priorAttempts) {
            // The original view already passed both memory and token guards. No summary replay.
            // Keep the reservation until the next main request takes over admission atomically.
            currentCoroutineContext().ensureActive()
            check(history.revision() == source.revision) { "History changed during optional summary" }
            proactiveDisabled = true
            summaryFailed = false
            admissionPending = true
            confirmedGenerationResponse = false
        }
        return false
    }

    /** Only advance an already validated view. Checkpoint digests and ledger evidence always
     * refer to the original messages, not the synthetic summary prefix sent to the model. */
    private fun summaryDelta(source: HistorySnapshot, end: Int): List<Message>? {
        val base = contextView?.sourceCount ?: 0
        if (end <= base) return null
        val prefix = source.messages.subList(0, end)
        return contextView?.messages(prefix) ?: prefix
    }

    /** Old-history compaction only; the active run's prefix is never partly stripped. */
    private suspend fun compactPrior(source: HistorySnapshot): Boolean {
        val policy = contextPolicy ?: return false
        val disk = history as? SqliteRunHistory ?: return false
        if (summaryFailed || serverLoopOpen || serverUnknown) return false
        val delta = summaryDelta(source, policy.priorMessageCount) ?: return false
        val records = tools.checkpointRecords(source.messages)
        // Only live/undecided local execution blocks ordinary compaction; accepted UNKNOWN effects
        // stay in the ledger and still gate later writes. Checkpoint continuation remains stricter.
        if (tools.compactionBlocked(records)) return false
        val beforeMessages = requestMessages(source)
        val fitsMemory = requestViewLimit.admits(beforeMessages)
        val before = if (fitsMemory) budget.tokens(copyRequest(config, beforeMessages)) ?: return false else null
        recordCompactionStatus(CompactionStatus.RUNNING, beforeTokens = before)
        val summary = try {
            summarize(source, delta, records, "${identity.sessionId}@${source.revision}")
        } catch (e: CancellationException) {
            recordCompactionStatus(CompactionStatus.FAILED, "Cancelled", before)
            throw e
        } catch (e: UncertainSummaryResponse) {
            recordCompactionStatus(CompactionStatus.FAILED, "Summary response uncertain", before)
            throw e
        } ?: run {
            recordCompactionStatus(CompactionStatus.FAILED, "Summary unavailable or rejected", before)
            return false
        }
        val saved = checkpoint(source, policy.priorMessageCount, summary, "VIEW", "Prior history summary", false,
            tools.currentCheckpointRecords(records))
        val summarized = toolView(saved.messages(source.messages))
        if (!requestViewLimit.admits(summarized)) {
            recordCompactionStatus(CompactionStatus.FAILED, "Summary exceeds memory limit", before)
            return false
        }
        val after = budget.tokens(copyRequest(config, summarized))
        if (before != null && (after == null || after >= before)) {
            recordCompactionStatus(CompactionStatus.FAILED, "No token reduction", before, after)
            return false
        }
        disk.saveCheckpoint(saved, CompactionEstimates(saved.id, before, after))
        contextView = saved
        recordCompactionStatus(CompactionStatus.SUCCEEDED, beforeTokens = before, afterTokens = after,
            summarized = policy.priorMessageCount)
        return true
    }

    /** Partition a validated history into indivisible turn boundaries (never splitting a ToolCall from its ToolResult). */
    private fun atomicTurnEndIndices(messages: List<Message>): List<Int> {
        val ends = mutableListOf<Int>()
        var i = 0
        while (i < messages.size) {
            i += if (messages[i].parts.any { it is ContentPart.ToolCall } && i + 1 < messages.size && messages[i + 1].role == Role.TOOL) 2 else 1
            ends += i
        }
        return ends
    }

    /** Rolling active-run compaction at complete tool-step boundaries when explicitly enabled. */
    private suspend fun compactActiveRun(source: HistorySnapshot, proactive: Boolean, deep: Boolean = false): Boolean {
        val policy = contextPolicy ?: return false
        if (!policy.autoCompactActiveRun || (policy.summaryModel == null && !hooks.hasCompactionHook) || summaryFailed) return false
        val disk = history as? SqliteRunHistory ?: return false
        if (serverLoopOpen || serverUnknown) return false
        if (proactive && summaryBudgetSpent() + 2 >= limits.maxRetries) return false
        val records = tools.checkpointRecords(source.messages)
        if (tools.compactionBlocked(records)) return false
        val existing = contextView
        val baseCount = existing?.sourceCount ?: 0
        val ends = atomicTurnEndIndices(source.messages)
        if (ends.isEmpty()) return false
        val capacity = budget.limit(config.model)
        val summaryReserve = policy.summaryModel?.request?.maxOutputTokens?.toLong() ?: 1024L
        var splitIndex = selectRetainedTailIndex(
            messages = source.messages,
            baseCount = baseCount,
            atomicEnds = ends,
            minTailTurns = if (deep) 1 else 2,
            maxTailTurns = if (deep) 1 else 4,
            fallbackKeep = if (proactive && !deep) 1 else 0,
        ) ?: return false
        if (!proactive && capacity != null) {
            fun fitsTail(split: Int): Boolean {
                val tail = source.messages.subList(split, source.messages.size)
                if (!requestViewLimit.admits(tail)) return false
                val tailTokens = budget.tokens(copyRequest(config, tail)) ?: return false
                return tailTokens + summaryReserve <= capacity
            }
            if (!fitsTail(splitIndex)) {
                // Step fallbackKeep down gradually (1, then 0) before sacrificing the latest turn.
                val keepOneEnd = ends.size - 2
                val keepOneSplit = if (keepOneEnd >= 0) ends[keepOneEnd] else -1
                if (keepOneSplit > baseCount && keepOneSplit > splitIndex &&
                    source.messages.subList(baseCount, keepOneSplit).any { it.role != Role.USER } &&
                    fitsTail(keepOneSplit)
                ) {
                    splitIndex = keepOneSplit
                } else {
                    val fullEnd = ends.last()
                    if (fullEnd > baseCount && source.messages.subList(baseCount, fullEnd).any { it.role != Role.USER }) {
                        splitIndex = fullEnd
                    }
                }
            }
        }
        val toSummarize = summaryDelta(source, splitIndex) ?: return false
        val beforeMessages = requestMessages(source)
        val beforeTokens = if (requestViewLimit.admits(beforeMessages)) budget.tokens(copyRequest(config, beforeMessages)) else null
        recordCompactionStatus(CompactionStatus.RUNNING, beforeTokens = beforeTokens)
        val attemptsBefore = summarySteps
        val summary = try {
            summarize(source, toSummarize, records, "${identity.sessionId}@${source.revision}")
        } catch (e: CancellationException) {
            recordCompactionStatus(CompactionStatus.FAILED, reason = "Cancelled", beforeTokens = beforeTokens)
            throw e
        } catch (e: UncertainSummaryResponse) {
            recordCompactionStatus(CompactionStatus.FAILED, reason = "Summary response uncertain", beforeTokens = beforeTokens)
            throw e
        } ?: run {
            recordCompactionStatus(CompactionStatus.FAILED, reason = "Summary unavailable or rejected", beforeTokens = beforeTokens)
            return false
        }
        val saved = checkpoint(source, splitIndex, summary, "VIEW", "Active run summary", false,
            tools.currentCheckpointRecords(records))
        val summarized = toolView(saved.messages(source.messages))
        if (!requestViewLimit.admits(summarized)) {
            recordCompactionStatus(CompactionStatus.FAILED, reason = "Summary exceeds memory limit", beforeTokens = beforeTokens)
            return false
        }
        val afterTokens = budget.tokens(copyRequest(config, summarized))
        if (beforeTokens != null && (afterTokens == null || afterTokens >= beforeTokens)) {
            recordCompactionStatus(CompactionStatus.FAILED, reason = "No token reduction", beforeTokens = beforeTokens, afterTokens = afterTokens)
            return false
        }
        disk.saveCheckpoint(saved, CompactionEstimates(saved.id, beforeTokens, afterTokens))
        contextView = saved
        if (!identity.unattended && completedToolBoundary && splitIndex > baseCount && summarySteps > attemptsBefore) {
            rollingCredits++
            completedToolBoundary = false
        }
        recordCompactionStatus(CompactionStatus.SUCCEEDED, beforeTokens = beforeTokens, afterTokens = afterTokens, summarized = splitIndex)
        return true
    }

    private suspend fun compactForBudget(source: HistorySnapshot): Boolean =
        (compactPrior(source) || compactActiveRun(source, proactive = false)).also { if (it) inputSample = null }

    /** Checkpoint creation never starts a new run. The host explicitly selects the returned ID.
     * A failed summary, unknown side effect, or open server loop yields a durable PAUSED record. */
    private suspend fun pauseContext(source: HistorySnapshot, reason: String): RunResult {
        val disk = history as? SqliteRunHistory
        if (contextPolicy == null || disk == null) return result(RunState.PAUSED, reason, serverUnknown)
        val remoteBlocked = serverUnknown
        val records = tools.checkpointRecords(source.messages)
        val localBlocked = tools.checkpointBlocked(records)
        val blocked = remoteBlocked || localBlocked
        // Commit a resumable *record*, not a continuation, before any billable summary call.
        disk.saveCheckpoint(checkpoint(source, source.messages.size, null, "PAUSED", reason, remoteBlocked, records)
            .copy(pauseClass = if (localBlocked && !remoteBlocked) "LOCAL_WAIT" else "REVIEW"))
        val summary = if (blocked || serverLoopOpen || summaryFailed || irreducible(source)) null
            else summaryDelta(source, source.messages.size)?.let { delta ->
                summarize(source, delta, records, "${identity.sessionId}@${source.revision}")
            }
        val budgetPause = !blocked && (reason.contains("budget", ignoreCase = true) || reason.contains("CONTEXT_TOO_LONG") ||
            reason.contains("Truncated response"))
        val saved = checkpoint(source, source.messages.size, summary,
            if (summary == null) "PAUSED" else "CONTINUATION", reason, remoteBlocked,
            tools.currentCheckpointRecords(records))
            .copy(pauseClass = if (localBlocked && !remoteBlocked) "LOCAL_WAIT" else if (budgetPause) "BUDGET" else "REVIEW")
        disk.saveCheckpoint(saved)
        return result(RunState.PAUSED, "$reason; checkpoint ${saved.id}" +
            if (summary == null) "; reduce input or choose a larger window" else "; summary continuation requires explicit selection", serverUnknown)
    }
    init {
        require(initialSteps >= 0 && initialRetries >= 0)
        // The executable directory and model-visible catalog cannot diverge.
        val expectedTools = tools.exposedModelTools
        require(config.tools.map { it.name }.toSet() == expectedTools.map { it.name }.toSet())
        require(config.tools.size == expectedTools.size)
        config.tools.forEach { t ->
            val e = expectedTools.single { it.name == t.name }
            require(t.description == e.description && t.inputSchema == e.inputSchema)
        }
    }
    private fun persistServerBarrier(reason: String) {
        val disk = history as? SqliteRunHistory ?: return
        val prior = disk.loadBarrier()
        disk.saveBarrier(prior?.copy(steps = maxOf(prior.steps, steps), retries = maxOf(prior.retries, retries))
            ?: ExecutionBarrier(identity.sessionId, identity.taskChainId, identity.runId, reason, steps, retries,
                UUID.randomUUID().toString()))
    }

    private fun refreshCheckpoint(saved: ContextCheckpoint, source: HistorySnapshot,
        records: List<InvocationRecord> = tools.checkpointRecords(source.messages)) = saved.copy(
        id = UUID.randomUUID().toString(), sessionId = identity.sessionId, taskChainId = identity.taskChainId,
        runId = identity.runId, unattended = identity.unattended, nextRunId = null,
        sourceRevision = source.revision, sourceCount = source.messages.size,
        sourceDigest = sourceDigestOf(source, source.messages.size), steps = steps, retries = retries,
        settingsKey = settingsKey(target.id, config, target.provider.contextConfigurationKey()),
        ledger = records, catalog = tools.definitions.sortedBy { it.modelName },
        kind = "PAUSED", summary = null, serverUnresolved = false)

    private fun result(state: RunState, reason: String, unknown: Boolean = false): RunResult {
        val unresolved = unknown || serverUnknown
        if (unresolved) persistServerBarrier(reason)
        // Admission state is not accounting. Retire only a resolved admission/local wait;
        // summary reservations, budget pauses and continuations must survive every exit.
        val disk = history as? SqliteRunHistory
        if (!unresolved && persistedPause == null && disk != null) {
            val saved = disk.loadCheckpoint()
            val source = history.runSnapshot()
            val records = tools.checkpointRecords(source.messages)
            val localBlocked = tools.localExecutionBlocked(records)
            val settled = saved == null || saved.kind in setOf("VIEW", "COMPLETE") || disk.checkpointReconciled(saved) ||
                saved.pauseClass == "ADMITTED" && (!admissionPending || confirmedGenerationResponse) ||
                saved.pauseClass == "LOCAL_WAIT" && !localBlocked
            if (settled && !localBlocked) {
                val completed = if (contextPolicy != null) checkpoint(source,
                    source.messages.size, null, "COMPLETE", reason, false, records)
                else saved?.let { refreshCheckpoint(it, source, records).copy(kind = "COMPLETE", pauseClass = "REVIEW", reason = reason) }
                if (completed != null) disk.saveCheckpoint(completed)
            }
        }
        return RunResult(state, reason, steps, retries, unresolved)
    }

    suspend fun run(): RunResult = run(chatTask = false)
    suspend fun runChatTask(): RunResult {
        require(history is SqliteRunHistory)
        return run(chatTask = true)
    }

    private suspend fun run(chatTask: Boolean): RunResult {
        check(started.compareAndSet(false, true)) { "Run is one-shot; do not replay a partially executed step" }
        val disk = history as? SqliteRunHistory
        disk?.beginRun()
        var failure: Throwable? = null
        try {
            return runStarted(chatTask)
        } catch (e: HistoryViewLimitException) {
            // Do not materialize the rejected transaction merely to construct another checkpoint.
            return RunResult(RunState.PAUSED, e.message!!, steps, retries,
                serverUnknown || serverLoopOpen || disk?.loadBarrier() != null || disk?.loadCheckpoint()?.serverUnresolved == true)
        } catch (e: UncertainSummaryResponse) {
            return result(RunState.PAUSED, "Summary response uncertain; host reconciliation required ($pressure)")
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            // Non-suspending: real cancellation and collaborator/storage exceptions obey the
            // same accounting rule. Never mask primary failure if the history writer is poisoned.
            try { persistAccounting() } catch (e: Throwable) {
                if (failure == null) throw e else failure.addSuppressed(e)
            } finally { disk?.endRun() }
        }
    }

    private suspend fun runStarted(chatTask: Boolean): RunResult {
        tools.freeze(identity)
        var view = history.runSnapshot()
        if (history !is SqliteRunHistory) validateHistory(view.messages)
        activeInputCount = view.messages.size
        restoreContext(view)
        persistedPause?.let { return result(RunState.PAUSED, it, serverUnknown) }
        localMediaFailure?.let { return RunResult(RunState.FAILED, it, steps, retries, false) }
        accountingActive = true
        // Cold recovery must know attendance even if the process dies during the first request.
        persistAccounting()
        // A newer interrupted task must not inherit the previous turn's completed status.
        if (chatTask) (history as SqliteRunHistory).saveChatResult(RunResult(RunState.PAUSED,
            "Run admitted; awaiting durable completion", steps, retries))
        if (rejectedContextReadmission) pressure = "context"
        if (rejectedContextReadmission && !compactForBudget(view))
            return pauseContext(view, "Model error: CONTEXT_TOO_LONG")
        val causes = mutableMapOf<String, Int>()
        // Transient failures share one budget per selected endpoint/model, regardless of error code.
        // Credentials are deliberately excluded: rotating a key must not reset this budget.
        val transientCauses = mutableMapOf<Pair<String, String>, Int>()
        var lastProactiveCompactSize = -1
        while (!limits.stepLimitReached(steps)) {
            currentCoroutineContext().ensureActive()
            val refresher = refreshToolsAtStepBoundary
            if (steps > 0 && refresher != null) {
                val refreshed = runCatching { refresher.invoke() }.getOrNull()
                if (refreshed != null && refreshed != tools.definitions) {
                    tools.updateDefinitions(refreshed)
                    config = chatRequest(config.model) {
                        requestId = config.requestId
                        system = config.system
                        messages = emptyList()
                        tools = this@AgentRunLoop.tools.exposedModelTools
                        toolChoice = config.toolChoice
                        parallelToolCalls = config.parallelToolCalls
                        reasoningLevel = config.reasoningLevel
                        maxOutputTokens = config.maxOutputTokens
                        temperature = config.temperature
                        topP = config.topP
                        stopSequences = config.stopSequences
                        responseSchema = config.responseSchema
                        extraBody = config.extraBody
                    }
                }
            }
            if (tools.continuationBlocked(identity))
                return result(RunState.PAUSED, "Tool execution or resource recovery unresolved")
            check(history.revision() == view.revision) { "History changed during active run" }
            val rawMessages = requestMessages(view)
            val prepared = target.provider.prepareToolMedia(copyRequest(config, rawMessages))
            var outgoing = if (contextPolicy?.dropIncompatibleReasoning == true && !compatible(target, prepared)) {
                stripIncompatibleReasoning(target, prepared) ?: prepared
            } else prepared
            if (!requestViewLimit.admits(outgoing.messages)) {
                pressure = "memory"
                if (!irreducible(view) && compactForBudget(view)) continue
                val trimmed = if (contextPolicy?.trimMemoryInRequestView == true) {
                    trimMessagesForMemoryBudget(outgoing.messages, requestViewLimit)?.let {
                        copyRequest(outgoing, it, requestId = outgoing.requestId)
                    }
                } else null
                if (trimmed != null && requestViewLimit.admits(trimmed.messages)) {
                    outgoing = trimmed
                } else {
                    return pauseContext(view, "Request memory budget exceeded; checkpoint required")
                }
            }
            val messages = cachedView(outgoing.messages).map { m ->
                if (cacheDisabled) message(m.role, *m.parts.toTypedArray()) else m
            }
            val baseRequest = copyRequest(config, messages, requestId = UUID.randomUUID().toString())
            val request = try {
                hooks.beforeModelRequest(identity, steps, baseRequest)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                baseRequest
            }
            // A wire estimator may reject incompatible history too (for example native
            // tool input that the ledger rejected). Preserve it via the checkpoint path
            // before asking the provider to serialize it for budget estimation.
            val effectiveRequest = if (compatible(target, request)) {
                request
            } else if (contextPolicy?.dropIncompatibleReasoning == true) {
                val stripped = stripIncompatibleReasoning(target, request)
                if (stripped != null && compatible(target, stripped)) stripped
                else return pauseContext(view, "Replay incompatible; checkpoint required")
            } else {
                return pauseContext(view, "Replay incompatible; checkpoint required")
            }
            val estimate = budget.tokens(effectiveRequest)
            val capacity = budget.limit(effectiveRequest.model)
            val softLimit = capacity ?: contextPolicy?.advisoryWindow
            val canTrim = contextPolicy?.autoCompactActiveRun == true && !identity.unattended &&
                !serverLoopOpen && !serverUnknown
            // Rebuild through provider preparation and hooks, then re-estimate the final request.
            if (canTrim && toolTrimLevel == 0 && estimate != null && softLimit != null &&
                estimate >= softLimit * 0.60 && toolView(rawMessages, 1) !== rawMessages) {
                toolTrimLevel = 1
                continue
            }
            if (estimate != null && capacity != null && estimate > capacity) {
                pressure = "context"
                if (!irreducible(view) && compactForBudget(view)) continue
                if (canTrim && toolTrimLevel < 3 && toolView(rawMessages, 3) !== rawMessages) {
                    toolTrimLevel = 3
                    continue
                }
                return pauseContext(view, "Request budget exceeded; checkpoint required")
            }
            val proactivePolicy = contextPolicy
            val projected = if (proactivePolicy?.measuredProactive == true) {
                inputSample?.takeIf { it.provider == target.id && it.model == request.model }
                    ?.let { sample -> estimate?.let { sample.projected(it) } }
                    // First request, restored chats and providers without usage have no baseline.
                    // Only attempt optional maintenance near saturation, never override a real sample.
                    ?: estimate?.takeIf { softLimit != null && it >= softLimit * 0.95 }
            } else estimate
            if (proactivePolicy != null && proactivePolicy.autoCompactActiveRun &&
                (proactivePolicy.summaryModel != null || hooks.hasCompactionHook) &&
                projected != null && estimate != null && softLimit != null && lastProactiveCompactSize != view.messages.size &&
                projected >= softLimit * (if (contextView == null && proactivePolicy.priorMessageCount > 0)
                    minOf(75, proactivePolicy.proactiveCompactPercent) else proactivePolicy.proactiveCompactPercent) / 100L) {
                lastProactiveCompactSize = view.messages.size
                pressure = "proactive"
                if (!irreducible(view) && proactiveCompact(view, deep = projected >= softLimit * 0.95)) continue
            }
            pressure = "other"
            if (!mediaSupported(target, effectiveRequest)) return result(RunState.FAILED, "Image input disabled for active model")
            // PAUSED confirms an open server loop even if the request was initially
            // classified as generation-only. Its continuation must not be retried blindly.
            val mode = if (serverLoopOpen) ModelExecutionMode.MAY_EXECUTE_SERVER_TOOLS
                else target.provider.resolveExecutionMode(effectiveRequest) // freeze BEFORE submission, including extraBody
            val admittedToolNames = target.provider.toolNamesForExecution(effectiveRequest).toSet()
            val reducer = ModelEventReducer(target.id, effectiveRequest.requestId)
            beforeModelSubmit()
            currentCoroutineContext().ensureActive()
            if (admissionPending) (history as? SqliteRunHistory)?.let { disk ->
                val reserved = if (contextPolicy != null) checkpoint(view, view.messages.size,
                    null, "PAUSED", "Admitted request awaiting durable response", false)
                else refreshCheckpoint(requireNotNull(disk.loadCheckpoint()), view)
                disk.saveCheckpoint(reserved.copy(pauseClass = "ADMITTED",
                    reason = "Admitted request awaiting durable response"))
            }
            journal.submitted(effectiveRequest.requestId, target.id, mode)
            var cancelled = false
            confirmedGenerationResponse = false
            val evidence = ResponseEvidence()
            // CRITICAL: Clamp maxOutputTokens ONLY on this ephemeral outbound request so
            // ContextCheckpoint.settingsKey (derived from config) is never mutated.
            val outboundMaxOutput = io.github.bytejuno.thetacore.agent.provider.MaxOutputTokensPolicy.resolveOutboundMaxOutputTokens(
                requestedMaxTokens = effectiveRequest.maxOutputTokens,
                contextWindow = capacity,
                estimatedInputChars = estimateRequestChars(effectiveRequest),
                minFloor = if (target.provider is io.github.bytejuno.thetacore.agent.provider.openai.OpenAiResponsesProvider) 16 else 1,
            )
            val outboundRequest = if (outboundMaxOutput != effectiveRequest.maxOutputTokens) {
                object : ChatRequest by effectiveRequest {
                    override val maxOutputTokens: Int? = outboundMaxOutput
                }
            } else {
                effectiveRequest
            }
            try {
                // Wrap creation as well as collection: synchronous chat() failures obey 2.8 too.
                evidence.observe(flow { emitAll(target.provider.chat(outboundRequest, target.credentials)) })
                    .validated(target.id, effectiveRequest.requestId, timeouts).collect {
                        reducer.accept(it)
                        if (it is ModelEvent.TextDelta || it is ModelEvent.ReasoningDelta || it is ModelEvent.ToolCallStart ||
                            it is ModelEvent.PartEnd && it.replay != null) reasoningOutputObserved = true
                        onEvent(effectiveRequest.requestId, it)
                    }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } finally {
                journal.finished(ModelAttempt(effectiveRequest.requestId, target.id, mode, reducer.assistantMessage(),
                    reducer.terminal, reducer.usage, cancelled, reducer.historyDisposition()))
            }
            val terminal = reducer.terminal!!
            confirmedGenerationResponse = evidence.confirms(terminal)
            if (admissionPending && !confirmedGenerationResponse && terminal is ModelEvent.Failed)
                return result(RunState.PAUSED, "Admitted response uncertain; host reconciliation required")
            if (terminal is ModelEvent.Failed) {
                val transient = terminal.error.code in setOf(ModelErrorCode.OVERLOADED, ModelErrorCode.SERVER,
                    ModelErrorCode.NETWORK, ModelErrorCode.TIMEOUT)
                val endpoint = target.id to effectiveRequest.model
                // 2.8 removes "this parameter" once, so each rejected parameter has its own attempt.
                val key = if (terminal.error.code == ModelErrorCode.UNSUPPORTED_PARAMETER)
                    "${terminal.error.code}:${terminal.error.param}" else terminal.error.code.name
                val n = if (transient) transientCauses.getOrDefault(endpoint, 0) else causes.getOrDefault(key, 0)
                val decision = recoveryDecision(terminal.error, mode, n)
                if (decision.serverUnknown) {
                    serverUnknown = true
                    return pauseContext(view, "Server execution state unknown")
                }
                // Summary reservations consume the task budget, but are not new assistant turns.
                // Inherited steps remain conservative evidence of a previously started run.
                if (canRemoveReasoning(effectiveRequest, terminal.error, mode, steps - summarySteps, reducer.assistantMessage(),
                        confirmedGenerationResponse, reasoningRemoved || reasoningOutputObserved) && summaryBudgetSpent() < limits.maxRetries) {
                    reasoningCapabilities.unsupported(target, effectiveRequest)
                    config = copyRequest(object : ChatRequest by config { override val reasoningLevel: String? = null }, emptyList())
                    reasoningRemoved = true; retries++; causes[key] = n + 1
                    persistAccounting()
                    continue
                }
                if (terminal.error.code == ModelErrorCode.UNSUPPORTED_PARAMETER && terminal.error.param == "cache_control" &&
                    !cacheDisabled && effectiveRequest.messages.any { it.cacheBreakpoint } && summaryBudgetSpent() < limits.maxRetries) {
                    cacheDisabled = true; retries++
                    persistAccounting()
                    continue
                }
                if (terminal.error.code == ModelErrorCode.CONTEXT_TOO_LONG) pressure = "context"
                if (terminal.error.code == ModelErrorCode.CONTEXT_TOO_LONG && n < 3 &&
                    summaryBudgetSpent() < limits.maxRetries && !irreducible(view)) {
                    // A provider can impose a smaller window than advertised. Each retry must
                    // advance a checkpoint or actually shorten a tool result, never rerun tools.
                    val nextLevel = if (n == 0) 2 else 3
                    if (canTrim && toolTrimLevel < nextLevel && toolView(rawMessages, nextLevel) !== rawMessages) {
                        toolTrimLevel = nextLevel
                        retries++
                        persistAccounting()
                        causes[key] = n + 1
                        continue
                    }
                    if (compactForBudget(view)) {
                        causes[key] = n + 1
                        continue
                    }
                }
                if (recover(decision, terminal.error, effectiveRequest)) {
                    if (transient) transientCauses[endpoint] = n + 1 else causes[key] = n + 1
                    continue
                }
                if (checkpointRequired || terminal.error.code == ModelErrorCode.CONTEXT_TOO_LONG)
                    return pauseContext(view, if (checkpointRequired) "Replay incompatible; checkpoint required" else "Model error: CONTEXT_TOO_LONG")
                // Persist only fixed stage labels, never provider text, arguments or credentials.
                val stage = if (terminal.error.code != ModelErrorCode.PROTOCOL) "" else when (terminal.error.message) {
                    "EOF without DONE or stream error", "DONE without finish_reason", "EOF without terminal",
                    "Missing terminal" -> ":END"
                    "Tool name changed", "Tool ID changed", "Missing tool index", "Missing function",
                    "Missing or invalid tool name" -> ":CALL"
                    else -> if (reducer.calls().isNotEmpty()) ":CALL" else ""
                }
                return result(RunState.FAILED, "Model error: ${terminal.error.code}$stage")
            }
            val finish = terminal as ModelEvent.Finished
            if (finish.reason == FinishReason.CONTEXT_EXCEEDED) pressure = "context"
            val assistant = reducer.assistantMessage()
            val calls = reducer.calls()
            val disposition = reducer.historyDisposition()
            if (finish.reason == FinishReason.REFUSAL || finish.reason == FinishReason.CONTENT_FILTER) {
                val n = causes.getOrDefault("refusal", 0)
                if (n == 0 && recover(RecoveryDecision(RecoveryAction.FALLBACK), null, effectiveRequest)) {
                    causes["refusal"] = 1; continue
                }
                if (checkpointRequired) return pauseContext(view, "Replay incompatible; checkpoint required")
                return result(RunState.FAILED, "Model refused response")
            }
            if (finish.reason in setOf(FinishReason.STOP, FinishReason.OTHER, FinishReason.TOOL_CALLS) && disposition == HistoryDisposition.DISCARD) {
                val n = causes.getOrDefault("empty", 0)
                if (n == 0 && recover(RecoveryDecision(RecoveryAction.RETRY), null, effectiveRequest)) {
                    causes["empty"] = 1; continue
                }
                return result(RunState.FAILED, "Empty model response")
            }
            val truncated = finish.reason in setOf(FinishReason.LENGTH, FinishReason.CONTEXT_EXCEEDED)
            if (truncated && disposition == HistoryDisposition.DISCARD) {
                val n = causes.getOrDefault("length", 0)
                if (finish.reason == FinishReason.LENGTH && n == 0 &&
                    recover(RecoveryDecision(RecoveryAction.INCREASE_OUTPUT), null, effectiveRequest)) {
                    causes["length"] = 1; continue
                }
                if (finish.reason == FinishReason.CONTEXT_EXCEEDED) {
                    if (contextPolicy?.autoCompactActiveRun == true && causes.getOrDefault("context_exceeded", 0) == 0 &&
                        !irreducible(view) && compactForBudget(view)) {
                        causes["context_exceeded"] = 1
                        continue
                    }
                    return pauseContext(view, "Truncated response; checkpoint required")
                }
                return result(RunState.PAUSED, "Truncated response; checkpoint or user decision required")
            }
            steps++
            // Reserve the count before pending intent, ledger registration or history append.
            val chatDisk = (history as? SqliteRunHistory)?.takeIf { chatTask }
            val finalAnswer = chatDisk != null && calls.isEmpty() && !truncated && !serverUnknown &&
                finish.reason != FinishReason.PAUSED && disposition != HistoryDisposition.DISCARD
            if (!finalAnswer) persistAccounting()
            val duplicate = false
            val execute = !truncated && !duplicate && reducer.toolCandidates().isNotEmpty()
            val step = effectiveRequest.requestId
            var executionFailure: Exception? = null
            if (calls.isNotEmpty()) {
                // Validate the whole batch before intent or registration, including with memory
                // history. Do not replace code units, partially register siblings or fabricate results.
                if (!HistoryCodec.toolInputsAreUtf8(HistoryCodec.encodeMessage(assistant))) {
                    return result(RunState.PAUSED,
                        "Tool step contains an unpaired Unicode surrogate in arguments, name or binding; no local tools registered")
                }
                // Persist the complete assistant before registration, so a process loss during
                // registration/execution can reconcile the entire ordered step from ledger truth.
                if (chatDisk != null) chatDisk.prepareStep(view.revision, identity, step, assistant,
                    tools.definitions.singleOrNull { it.toolKey == "host/blob_read" }, effectiveRequest.model)
                else history.prepareStep(view.revision, identity, step, assistant)
                try {
                    val reason = when {
                        truncated -> null // Protocol 2.7 requires truncation results even at the repeat limit.
                        finish.reason == FinishReason.PAUSED -> NonExecutionReason.MODEL_PAUSED
                        else -> null
                    }
                    tools.register(identity, step, calls, cancelled = !execute, reason = reason,
                        admittedToolNames = admittedToolNames)
                    if (execute) tools.execute(calls)
                    currentCoroutineContext().ensureActive()
                } catch (e: Exception) {
                    if (e is ToolStepPaused && chatDisk != null && currentCoroutineContext().isActive) {
                        // The full response/step is durable. Do not cancel queued calls or append
                        // synthetic results. The host resumes these bindings without regenerating
                        // the model turn, and still rechecks approval, isolation and actual exit.
                        return RunResult(RunState.PAUSED, "Tool step admission paused: ${e.message}", steps, retries)
                    }
                    executionFailure = e
                    // Never retry this generation, even if submit threw before returning a handle.
                    // Complete the full registered batch using ledger truth, not CANCELLED/NONE guesses.
                    try { tools.cancelRemaining(calls) } catch (cleanup: Exception) { e.addSuppressed(cleanup) }
                }
            }
            // Non-suspending atomic append also runs in a cancelled context. If storage is uncertain,
            // propagate and halt; ledger/journal retain evidence for host reconciliation. No retry.
            try {
                if (disposition != HistoryDisposition.DISCARD) {
                    val batch = if (calls.isEmpty()) listOf(assistant)
                        else listOf(assistant, tools.results(identity, step, calls))
                    if (finalAnswer) requireNotNull(chatDisk).appendChatAnswer(view.revision, assistant,
                        RunAccounting(identity.sessionId, identity.taskChainId, identity.runId, steps, retries, identity.unattended),
                        tools.canRetireChatChain(identity), effectiveRequest.model)
                    else if (chatDisk != null && calls.isEmpty()) chatDisk.appendChatStep(view.revision, batch, effectiveRequest.model)
                    else history.append(view.revision, batch)
                    if (finalAnswer) accountingActive = false // Final counters committed with the answer.
                    view = history.runSnapshot()
                    if (calls.isNotEmpty() && executionFailure == null && finish.reason == FinishReason.TOOL_CALLS)
                        completedToolBoundary = true
                    inputSample = if (estimate != null && confirmedGenerationResponse && finish.reason == FinishReason.TOOL_CALLS)
                        reducer.usage?.inputTokens?.takeIf { it > 0 }?.let {
                            // Provider usage excludes the output space already included in ContextBudget.
                            val reserve = (budget as? ContextBudget)?.outputReserve(effectiveRequest) ?: 0L
                            InputSample(target.id, request.model, it.coerceAtMost(Long.MAX_VALUE - reserve) + reserve, estimate)
                        }
                    else null
                    admissionPending = false
                }
            } catch (e: Exception) {
                executionFailure?.let { e.addSuppressed(it) }
                throw e
            }
            // Update before *any* terminal path (tool error/limits included).
            serverLoopOpen = finish.reason == FinishReason.PAUSED
            if (!serverLoopOpen && !truncated && disposition != HistoryDisposition.DISCARD)
                (history as? SqliteRunHistory)?.completeServerExecution(identity)
            val localBlocked = calls.isNotEmpty() && tools.localExecutionBlocked(tools.checkpointRecords(view.messages))
            if (localBlocked && !serverUnknown && !serverLoopOpen && contextPolicy != null) {
                (history as? SqliteRunHistory)?.saveCheckpoint(checkpoint(view, view.messages.size,
                    null, "PAUSED", "Tool execution or effect unresolved", false).copy(pauseClass = "LOCAL_WAIT"))
            }
            executionFailure?.let {
                // A collaborator's own cancelled Deferred or withTimeout is not cancellation of this run.
                if (it is CancellationException && !currentCoroutineContext().isActive) throw it
                return result(RunState.PAUSED, "Tool step interrupted: ${it.message}")
            }
            if (localBlocked)
                return pauseContext(view, "Tool execution or effect unresolved")
            if (truncated) {
                if (finish.reason == FinishReason.CONTEXT_EXCEEDED) {
                    if (contextPolicy?.autoCompactActiveRun == true && causes.getOrDefault("context_exceeded", 0) == 0 &&
                        !irreducible(view) && compactForBudget(view)) {
                        causes["context_exceeded"] = 1
                        continue
                    }
                    return pauseContext(view, "Truncated response; checkpoint required")
                }
                return result(RunState.PAUSED, "Truncated response; checkpoint or user decision required", false)
            }
            serverLoopOpen = finish.reason == FinishReason.PAUSED
            if (finish.reason == FinishReason.PAUSED) {
                if (disposition == HistoryDisposition.DISCARD)
                    return result(RunState.PAUSED, "Missing server continuation history", false)
                if (++paused > limits.maxPaused) return result(RunState.PAUSED, "Server continuation limit")
            } else {
                if (calls.isEmpty()) return result(RunState.COMPLETED, finish.rawReason ?: finish.reason.name)
                paused = 0 // The server loop ended; maxPaused bounds one continuation chain, maxSteps the run.
            }
            // Never splice input into streaming output, an unfinished call/result pair, a
            // server continuation or a retry. The owner serializes selection with queue edits.
            if (steerAtToolBoundary != null && chatDisk != null && !identity.unattended &&
                finish.reason == FinishReason.TOOL_CALLS && calls.isNotEmpty() && !serverUnknown &&
                disposition != HistoryDisposition.DISCARD && !limits.stepLimitReached(steps) &&
                !tools.continuationBlocked(identity)) {
                currentCoroutineContext().ensureActive()
                val revision = view.revision
                var appended = false
                steerAtToolBoundary.invoke { item ->
                    chatDisk.appendSteering(revision, identity, item).also { if (it) appended = true }
                }
                if (appended) {
                    view = history.runSnapshot()
                    activeInputCount = view.messages.size
                }
            }
            causes.clear()
            if (toolTrimLevel > 1) toolTrimLevel = 1
            transientCauses.clear()
        }
        return result(RunState.PAUSED, "Step limit")
    }

    private suspend fun compatible(target: ModelTarget, request: ChatRequest): Boolean =
        target.provider.resolveReplayCompatibility(request.messages, request.model)

    /**
     * Request-view-only helper for cross-model switching: removes foreign/incompatible Reasoning parts
     * (and non-replayable Gemini-style text/tool replay metadata) while preserving every Text, Media,
     * and paired ToolCall/ToolResult untouched. Original SQLite history is never modified.
     */
    private fun stripIncompatibleReasoning(target: ModelTarget, request: ChatRequest): ChatRequest? {
        var changed = false
        val cleaned = buildList {
            for (msg in request.messages) {
                if (target.provider.canReplayMessage(msg, request.model)) {
                    add(msg)
                    continue
                }
                val keptParts = msg.parts.mapNotNull { part ->
                    when {
                        part is ContentPart.Reasoning -> {
                            if (part.replay != null && target.provider.canReplay(part.replay!!, request.model)) part
                            else {
                                changed = true
                                null
                            }
                        }
                        part.replay != null && !target.provider.canReplay(part.replay!!, request.model) -> {
                            changed = true
                            when (part) {
                                is ContentPart.Text -> textPart(part.text)
                                is ContentPart.ToolCall -> toolCallPart(part.binding, part.name, part.argsJson)
                                is ContentPart.Media -> mediaPart(part.kind, part.blob)
                                else -> part
                            }
                        }
                        else -> part
                    }
                }
                if (keptParts.isNotEmpty()) {
                    add(message(msg.role, *keptParts.toTypedArray(), cacheBreakpoint = msg.cacheBreakpoint))
                } else {
                    changed = true
                }
            }
        }
        if (!changed || cleaned.isEmpty()) return null
        return copyRequest(request, cleaned, requestId = request.requestId)
    }

    private fun hasUnsupportedMedia(target: ModelTarget, model: String, messages: List<Message>): Boolean =
        messages.any { m ->
            m.parts.filterIsInstance<ContentPart.Media>().any { media ->
                !target.provider.supportsMediaInput(media.kind, model)
            }
        }

    private fun mediaSupported(target: ModelTarget, request: ChatRequest): Boolean =
        !hasUnsupportedMedia(target, request.model, request.messages)

    private suspend fun recover(decision: RecoveryDecision, error: ModelError?, request: ChatRequest): Boolean {
        val action = decision.action ?: return false
        if (action == RecoveryAction.REMOVE_PARAMETER && isReasoningParameter(error?.param)) return false
        // A durable rolling summary is not a failed model request. Keep the original
        // per-cause caps, wait ceiling, and uncertainty checks for every actual retry.
        // Never truncate Retry-After to fit the remaining budget and send early.
        if (summaryBudgetSpent() >= limits.maxRetries || decision.delayMs > retryWaitRemainingMs ||
            decision.delayMs == Long.MAX_VALUE) return false
        val proposal = try {
            when (action) {
                RecoveryAction.RETRY -> RecoveryProposal(target, request)
                RecoveryAction.ROTATE_CREDENTIALS -> recovery.recover(action, error, target, request) ?: RecoveryProposal(target, request)
                else -> recovery.recover(action, error, target, request) ?: return false
            }
        } catch (e: CancellationException) {
            // A strategy's local timeout is a failed recovery; only real cancellation ends the run.
            if (!currentCoroutineContext().isActive) throw e
            return false
        }
        val next = copyRequest(proposal.request)
        // Recovery may change a credential/model/output limit or remove an optional parameter,
        // never mutate the tool catalog, reasoning configuration, system, or live history.
        if (next.messages != request.messages || next.tools != request.tools || next.system != request.system ||
            next.reasoningLevel != request.reasoningLevel) return false
        val expected = copyRequest(object : ChatRequest by request {
            override val model = if (action == RecoveryAction.FALLBACK) next.model else request.model
            override val maxOutputTokens = if (action in setOf(RecoveryAction.INCREASE_OUTPUT, RecoveryAction.SHRINK_REQUEST))
                next.maxOutputTokens else request.maxOutputTokens
            override val temperature = if (action == RecoveryAction.REMOVE_PARAMETER && error?.param == "temperature") null else request.temperature
            override val topP = if (action == RecoveryAction.REMOVE_PARAMETER && error?.param == "top_p") null else request.topP
            override val parallelToolCalls = if (action == RecoveryAction.REMOVE_PARAMETER && error?.param == "parallel_tool_calls") null else request.parallelToolCalls
            override val responseSchema = if (action == RecoveryAction.REMOVE_PARAMETER && error?.param == "response_format") null else request.responseSchema
            override val stopSequences = if (action == RecoveryAction.REMOVE_PARAMETER && error?.param == "stop") emptyList() else request.stopSequences
            override val extraBody = if (action == RecoveryAction.REMOVE_PARAMETER && error?.param?.let { it in request.extraBody } == true)
                JsonObject(request.extraBody.filterKeys { it != error?.param }) else request.extraBody
        }, requestId = next.requestId)
        if (next != expected) return false
        if (action != RecoveryAction.FALLBACK && (proposal.target.id != target.id || proposal.target.provider !== target.provider)) return false
        if (action == RecoveryAction.SHRINK_REQUEST) {
            val before = budget.tokens(request) ?: return false
            val after = budget.tokens(next) ?: return false
            if (after <= 0 || after >= before) return false
        }
        if (action == RecoveryAction.INCREASE_OUTPUT &&
            (next.maxOutputTokens ?: 0) <= (request.maxOutputTokens ?: 0)) return false
        if (action == RecoveryAction.REMOVE_PARAMETER && !removed(error?.param, request, next)) return false
        if (action == RecoveryAction.FALLBACK && proposal.target == target && next.model == request.model) return false
        if (!compatible(proposal.target, next)) { checkpointRequired = true; return false }
        if (!mediaSupported(proposal.target, next)) return false
        retries++
        retryWaitRemainingMs -= decision.delayMs
        persistAccounting()
        delay(decision.delayMs)
        target = proposal.target.copy()
        config = copyRequest(next, emptyList())
        return true
    }

    private fun estimateRequestChars(request: ChatRequest): Long {
        var total = (request.system?.length ?: 0).toLong() +
            request.tools.sumOf { it.name.length.toLong() + it.description.length.toLong() + it.inputSchema.toString().length }
        for (m in request.messages) total += estimateMessageChars(m)
        return total
    }

    private fun removed(param: String?, before: ChatRequest, after: ChatRequest): Boolean = when (param) {
        "temperature" -> before.temperature != null && after.temperature == null
        "top_p" -> before.topP != null && after.topP == null
        "parallel_tool_calls" -> before.parallelToolCalls != null && after.parallelToolCalls == null
        "response_format" -> before.responseSchema != null && after.responseSchema == null
        "stop" -> before.stopSequences.isNotEmpty() && after.stopSequences.isEmpty()
        else -> param != null && param in before.extraBody && param !in after.extraBody
    }
}
