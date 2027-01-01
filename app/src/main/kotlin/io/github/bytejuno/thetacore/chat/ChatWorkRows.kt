package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.ledger.Effect
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.InstanceState
import io.github.bytejuno.thetacore.agent.ledger.Risk
import io.github.bytejuno.thetacore.agent.protocol.ContentPart

/** A range in the visible parts, never a replacement for the original messages or ledger records. */
internal data class WorkRow(val first: Int, val size: Int = 1)

internal fun InvocationRecord.isTimelineSuccess(): Boolean = state == Status.SUCCEEDED &&
    result?.effect != Effect.UNKNOWN && !recoveryPending && pending == null

/** Both automatic folding and the standalone failure row must keep uncertain outcomes prominent. */
internal fun InvocationRecord.needsTimelineReview(): Boolean =
    restartRequired || (state.terminal && instance?.state == InstanceState.UNCONFIRMED) ||
        result?.inconsistentRead == true || result?.output?.warning != null ||
        result?.effect == Effect.UNKNOWN || evidence.any { it.outcome?.effect == Effect.UNKNOWN } ||
        (state.terminal && state != Status.SUCCEEDED && result?.effect != Effect.NONE)

/** Presentation only. There is no retry-parent ID. Match consecutive identical reads
 * across distinct steps, never parallel siblings, writes or uncertain outcomes. */
internal fun recoveredReads(calls: List<ContentPart.ToolCall>, state: ChatState): Set<String> {
    if (calls.size < 2 || calls.none { state.records[it.binding.callId]?.state == Status.FAILED }) return emptySet()
    val records = calls.map { state.records[it.binding.callId] ?: return emptySet() }
    val stepSizes = records.groupingBy { it.input.stepId }.eachCount()
    val recovered = mutableSetOf<String>()
    var next: InvocationRecord? = null
    for (record in records.asReversed()) {
        val result = record.result
        val id = record.callId
        val input = record.input
        if (input.sessionId != state.sessionId || stepSizes[input.stepId] != 1 || input.definition == null ||
            record.effectiveRisk != Risk.READ || record.executionArgs == null || record.instance?.state != InstanceState.EXIT_CONFIRMED ||
            record.restartRequired || record.recoveryPending || record.pending != null || record.isolation != null ||
            id in state.recoveries || id in state.toolInputs || result == null || result.effect != Effect.NONE ||
            result.inconsistentRead || result.output?.warning != null || !result.output?.media.isNullOrEmpty()) {
            next = null
            continue
        }
        val later = next
        if (record.state == Status.SUCCEEDED) next = record
        else if (record.state == Status.FAILED && later != null && input.runId == later.input.runId &&
            input.taskChainId == later.input.taskChainId && input.definition == later.input.definition &&
            record.executionArgs == later.executionArgs) recovered += id
        else next = null
    }
    return recovered
}

/** Keep at least the last three rows and stop before anything needing inspection. */
internal fun earlierWorkRows(rows: List<WorkRow>, parts: List<ContentPart>, state: ChatState,
    reading: Set<String> = emptySet()): Int {
    val count = rows.dropLast(3).takeWhile { row ->
        when (val part = parts[row.first]) {
            is ContentPart.Reasoning, is ContentPart.Text -> true
            is ContentPart.ToolCall -> part.binding.callId !in reading && completedOperation(part, state) != null
            else -> false
        }
    }.size
    return if (count >= 2) count else 0
}

private data class CompletedOperation(val runId: String, val name: String, val toolKey: String?, val owner: String?)

internal fun ContentPart.ToolCall.canFoldInHistory(state: ChatState): Boolean = completedOperation(this, state) != null

private fun completedOperation(part: ContentPart, state: ChatState): CompletedOperation? {
    val call = part as? ContentPart.ToolCall ?: return null
    val id = call.binding.callId
    val record = state.records[id] ?: return null
    if (!record.isTimelineSuccess() || record.restartRequired || id in state.recoveries ||
        forceToolExpanded(record, id in state.toolInputs)) return null
    val result = record.result ?: return null
    if (result.inconsistentRead || result.output?.warning != null || !result.output?.media.isNullOrEmpty()) return null
    val definition = record.input.definition
    return CompletedOperation(record.input.runId, call.name, definition?.toolKey, definition?.owner)
}

/** Only merge adjacent, successful calls. A note, thought or actionable step always breaks a run. */
internal fun workRows(parts: List<ContentPart>, state: ChatState, reading: Set<String> = emptySet()): List<WorkRow> = buildList<WorkRow> {
    var previous: CompletedOperation? = null
    var streak = 0
    parts.forEachIndexed { index, part ->
        val operation = if (part is ContentPart.ToolCall && part.binding.callId in reading) null
            else completedOperation(part, state)
        streak = if (operation != null && operation == previous) streak + 1 else 1
        when {
            streak < 3 -> add(WorkRow(index))
            streak == 3 -> {
                removeAt(lastIndex)
                this[lastIndex] = WorkRow(index - 2, 3)
            }
            else -> this[lastIndex] = WorkRow(index - streak + 1, streak)
        }
        previous = operation
    }
}
