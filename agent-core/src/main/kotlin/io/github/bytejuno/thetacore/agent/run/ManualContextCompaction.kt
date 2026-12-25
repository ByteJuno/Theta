package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.FrozenDefinition
import io.github.bytejuno.thetacore.agent.ledger.InvocationLedger
import io.github.bytejuno.thetacore.agent.ledger.atLedgerPrecision
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.CancellationException
import java.util.UUID

data class ManualCompactionResult(
    val compacted: Boolean,
    val summarizedMessages: Int = 0,
    val beforeEstimatedTokens: Long? = null,
    val afterEstimatedTokens: Long? = null,
    val noReduction: Boolean = false,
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
    roleplay: Boolean = false,
    onStatus: ((CompactionStatusRecord) -> Unit)? = null,
): ManualCompactionResult {
    fun reportStatus(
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
        runCatching { disk.saveCompactionStatus(record) }
        onStatus?.invoke(record)
    }
    if (disk.hasPendingIntent() || disk.loadBarrier() != null || disk.retryReconciliation() != null ||
        disk.loadCheckpoint()?.serverUnresolved == true) return ManualCompactionResult(false)
    val source = disk.runSnapshot()
    if (source.messages.size < 2) return ManualCompactionResult(false)
    val records = source.messages.flatMap { it.parts.filterIsInstance<ContentPart.ToolCall>() }
        .mapNotNull { ledger.get(it.binding.callId) }
    if (records.any { !it.state.terminal || it.pending != null || it.recoveryPending }) {
        return ManualCompactionResult(false)
    }
    val existing = disk.loadView()?.takeIf {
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
    val splitIndex = selectRetainedTailIndex(
        messages = source.messages,
        baseCount = baseCount,
        atomicEnds = atomicEnds,
        minTailTurns = 1,
        maxTailTurns = 1,
        fallbackKeep = 0,
    ) ?: return ManualCompactionResult(false)
    val toSummarize = if (existing == null) source.messages.subList(0, splitIndex)
        else listOf(existing.prefixMessage()) + source.messages.subList(existing.sourceCount, splitIndex)
    val beforeMessages = existing?.messages(source.messages) ?: source.messages
    val beforeTokens = runCatching { budget.tokens(copyRequest(request, beforeMessages)) }.getOrNull()
    val reference = "${identity.sessionId}@${source.revision}"
    val safeGoal = goal.trim().ifEmpty { "Conversation" }
    reportStatus(CompactionStatus.RUNNING, beforeTokens = beforeTokens)
    val hookSummary = try {
        hooks.onCompactContext(identity, toSummarize, reference, safeGoal, budget.limit(request.model))
    } catch (e: CancellationException) {
        reportStatus(CompactionStatus.FAILED, reason = "Cancelled", beforeTokens = beforeTokens)
        throw e
    } catch (_: Throwable) {
        null
    }
    val summarizer = ContextSummarizer(
        summaryModel,
        journal,
        timeouts,
        disk::createSummarySpool,
        roleplay = roleplay,
        truncateOversizedToolResults = true,
    ) { disk.revision() == source.revision }
    val summary = try {
        hookSummary?.takeIf { isValidSummaryOutput(it) }
            ?: summarizer.compact(toSummarize, reference)
            ?: run {
                // Fallback when legacy images or reasoning replay caused ContextSummarizer to reject media/memory:
                // compact text + compact media placeholders without mutating original durable history.
                val sanitized = stripMediaAndReplayForCompaction(toSummarize) ?: return@run null
                summarizer.compact(sanitized, reference)
            }
    } catch (e: CancellationException) {
        reportStatus(CompactionStatus.FAILED, reason = "Cancelled", beforeTokens = beforeTokens)
        throw e
    } catch (e: UncertainSummaryResponse) {
        reportStatus(CompactionStatus.FAILED, reason = "Summary response uncertain", beforeTokens = beforeTokens)
        return ManualCompactionResult(false, beforeEstimatedTokens = beforeTokens)
    } ?: run {
        reportStatus(CompactionStatus.FAILED, reason = "Summary unavailable or rejected", beforeTokens = beforeTokens)
        return ManualCompactionResult(false, beforeEstimatedTokens = beforeTokens)
    }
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
        settingsKey = settingsKey(target.id, request, target.provider.contextConfigurationKey()),
        goal = safeGoal,
        steps = disk.accountingSteps(identity.taskChainId),
        retries = disk.accountingRetries(identity.taskChainId),
        kind = "VIEW",
        summary = summary,
        reason = "Manual context compaction",
        serverUnresolved = false,
        ledger = records.map { it.atLedgerPrecision() },
        catalog = definitions.sortedBy { it.modelName },
        pauseClass = "REVIEW",
        budgetKey = "",
    )
    val afterMessages = saved.messages(source.messages)
    val afterTokens = runCatching { budget.tokens(copyRequest(request, afterMessages)) }.getOrNull()
    if (beforeTokens != null && afterTokens != null && afterTokens >= beforeTokens) {
        // A media-heavy conversation can still be unblocked by a summary with a similar token count.
        val limit = summaryModel.memoryLimit
        if (limit.admits(beforeMessages) || !limit.admits(afterMessages)) {
            reportStatus(CompactionStatus.FAILED, reason = "No token reduction", beforeTokens = beforeTokens, afterTokens = afterTokens)
            return ManualCompactionResult(false, beforeEstimatedTokens = beforeTokens,
                afterEstimatedTokens = afterTokens, noReduction = true)
        }
    }
    disk.saveCheckpoint(saved, CompactionEstimates(saved.id, beforeTokens, afterTokens))
    reportStatus(
        CompactionStatus.SUCCEEDED,
        beforeTokens = beforeTokens,
        afterTokens = afterTokens,
        summarized = splitIndex,
    )
    return ManualCompactionResult(
        compacted = true,
        summarizedMessages = splitIndex,
        beforeEstimatedTokens = beforeTokens,
        afterEstimatedTokens = afterTokens,
    )
}

private fun stripMediaAndReplayForCompaction(messages: List<Message>): List<Message>? {
    var changed = false
    val cleaned = messages.map { msg ->
        var msgChanged = false
        val nextParts = msg.parts.mapNotNull { part ->
            when (part) {
                is ContentPart.Media -> {
                    msgChanged = true; changed = true
                    textPart("[User image omitted during compaction: ${part.blob.mimeType}; blob ${part.blob.id}]")
                }
                is ContentPart.Reasoning -> {
                    msgChanged = true; changed = true
                    part.summary?.takeIf { it.isNotBlank() }?.let(::textPart)
                }
                is ContentPart.ToolResult -> {
                    var trChanged = false
                    val nextContent = part.content.map { child ->
                        if (child is ContentPart.Media) {
                            trChanged = true; msgChanged = true; changed = true
                            textPart("[Tool media omitted during compaction: ${child.blob.mimeType}; blob ${child.blob.id}]")
                        } else child
                    }
                    if (trChanged) toolResultPart(part.callId, nextContent, part.isError) else part
                }
                else -> if (part.replay != null) {
                    msgChanged = true; changed = true
                    when (part) {
                        is ContentPart.Text -> textPart(part.text)
                        is ContentPart.ToolCall -> toolCallPart(part.binding, part.name, part.argsJson)
                        else -> part
                    }
                } else part
            }
        }
        when {
            !msgChanged -> msg
            nextParts.isNotEmpty() -> message(msg.role, *nextParts.toTypedArray(), cacheBreakpoint = msg.cacheBreakpoint)
            else -> message(msg.role, textPart("[Omitted during compaction]"), cacheBreakpoint = msg.cacheBreakpoint)
        }
    }
    return if (changed) cleaned else null
}
