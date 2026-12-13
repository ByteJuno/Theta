package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.FrozenDefinition
import io.github.bytejuno.thetacore.agent.ledger.InvocationLedger
import io.github.bytejuno.thetacore.agent.ledger.InstanceState
import io.github.bytejuno.thetacore.agent.ledger.atLedgerPrecision
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.CancellationException
import java.util.UUID

data class ManualCompactionResult(
    val compacted: Boolean,
    val summarizedMessages: Int = 0,
    val beforeEstimatedTokens: Long? = null,
    val afterEstimatedTokens: Long? = null,
)

/**
 * User-triggered non-destructive context compaction between runs.
 * Writes an atomic derived VIEW checkpoint without mutating original durable history.
 */
suspend fun compactSessionContext(
    disk: SqliteRunHistory,
    identity: RunIdentity,
    target: ModelTarget,
    request: ChatRequest,
    summaryModel: SummaryModel,
    definitions: List<FrozenDefinition>,
    ledger: InvocationLedger,
    budget: RequestBudget,
    goal: String,
    journal: RunJournal = StoredRunJournal(disk),
    timeouts: EventTimeouts = EventTimeouts(),
    hooks: AgentRunHooks = AgentRunHooks.NONE,
): ManualCompactionResult {
    if (disk.hasPendingIntent() || disk.loadBarrier() != null || disk.retryReconciliation() != null ||
        disk.loadCheckpoint()?.serverUnresolved == true) return ManualCompactionResult(false)
    val source = disk.runSnapshot()
    if (source.messages.size < 2) return ManualCompactionResult(false)
    val records = source.messages.flatMap { it.parts.filterIsInstance<ContentPart.ToolCall>() }
        .map { ledger.get(it.binding.callId) ?: return ManualCompactionResult(false) }
    if (records.any { !it.state.terminal || it.pending != null || it.recoveryPending ||
            it.instance?.state == InstanceState.UNCONFIRMED }) {
        return ManualCompactionResult(false)
    }
    // A matching history prefix alone is not sufficient after switching model/persona.
    val key = settingsKey(target.id, request, target.provider.contextConfigurationKey())
    val catalog = definitions.sortedBy { it.modelName }
    val evidence = records.associate { it.callId to it.atLedgerPrecision() }
    val existing = disk.loadView()?.takeIf { view ->
        view.settingsKey == key && view.catalog == catalog &&
            view.ledger.all { evidence[it.callId] == it.atLedgerPrecision() }
    }?.takeIf {
        it.version == 1 && it.sourceRevision <= source.revision && it.sourceCount in 0..source.messages.size &&
            it.sourceDigest == disk.verifiedSourceDigest(source, it.sourceCount)
    }
    val baseCount = existing?.sourceCount ?: 0
    val atomicEnds = mutableListOf<Int>()
    var i = 0
    while (i < source.messages.size) {
        i += if (source.messages[i].parts.any { it is ContentPart.ToolCall } &&
            i + 1 < source.messages.size && source.messages[i + 1].role == Role.TOOL) 2 else 1
        atomicEnds += i
    }
    if (atomicEnds.isEmpty()) return ManualCompactionResult(false)
    // Prefer keeping the latest turn verbatim; if everything is in the latest turn, compact up to all messages.
    val splitIndex = atomicEnds.dropLast(1).lastOrNull { it > baseCount }
        ?: atomicEnds.lastOrNull { it > baseCount }
        ?: return ManualCompactionResult(false)
    val deltaSlice = source.messages.subList(baseCount, splitIndex)
    if (deltaSlice.none { it.role != Role.USER }) return ManualCompactionResult(false)
    val toSummarize = if (existing == null) source.messages.subList(0, splitIndex)
        else listOf(existing.prefixMessage()) + source.messages.subList(existing.sourceCount, splitIndex)
    val beforeMessages = existing?.messages(source.messages) ?: source.messages
    val beforeTokens = runCatching { budget.tokens(copyRequest(request, beforeMessages)) }.getOrNull()
    val reference = "${identity.sessionId}@${source.revision}"
    val safeGoal = goal.trim().ifEmpty { "Conversation" }
    val hookSummary = try {
        hooks.onCompactContext(identity, toSummarize, reference, safeGoal, budget.limit(request.model))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
    val summary = hookSummary?.takeIf { it.isNotBlank() } ?: ContextSummarizer(
        summaryModel,
        journal,
        timeouts,
        disk::createSummarySpool,
    ) { disk.revision() == source.revision }.compact(toSummarize, reference)
        ?: return ManualCompactionResult(false, beforeEstimatedTokens = beforeTokens)
    val saved = ContextCheckpoint(
        id = UUID.randomUUID().toString(),
        sessionId = identity.sessionId,
        taskChainId = identity.taskChainId,
        runId = identity.runId,
        nextRunId = null,
        unattended = false,
        sourceRevision = source.revision,
        sourceCount = splitIndex,
        sourceDigest = disk.verifiedSourceDigest(source, splitIndex),
        settingsKey = key,
        goal = safeGoal,
        steps = disk.accountingSteps(identity.taskChainId),
        retries = disk.accountingRetries(identity.taskChainId),
        kind = "VIEW",
        summary = summary,
        reason = "Manual context compaction",
        serverUnresolved = false,
        ledger = records.map { it.atLedgerPrecision() },
        catalog = catalog,
        pauseClass = "REVIEW",
        budgetKey = "",
    )
    disk.saveCheckpoint(saved)
    val afterTokens = runCatching { budget.tokens(copyRequest(request, saved.messages(source.messages))) }.getOrNull()
    return ManualCompactionResult(
        compacted = true,
        summarizedMessages = splitIndex,
        beforeEstimatedTokens = beforeTokens,
        afterEstimatedTokens = afterTokens,
    )
}
