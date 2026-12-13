package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.protocol.ContentPart

/** A range in the visible parts, never a replacement for the original messages or ledger records. */
internal data class WorkRow(val first: Int, val size: Int = 1)

private data class CompletedOperation(val runId: String, val name: String, val toolKey: String?, val owner: String?)

private fun completedOperation(part: ContentPart, state: ChatState): CompletedOperation? {
    val call = part as? ContentPart.ToolCall ?: return null
    val id = call.binding.callId
    val record = state.records[id] ?: return null
    if (record.state != Status.SUCCEEDED || id in state.recoveries ||
        forceToolExpanded(record, id in state.toolInputs)) return null
    val result = record.result ?: return null
    if (result.inconsistentRead || result.output?.warning != null || !result.output?.media.isNullOrEmpty()) return null
    val definition = record.input.definition
    return CompletedOperation(record.input.runId, call.name, definition?.toolKey, definition?.owner)
}

/** Only merge adjacent, successful calls. A note, thought or actionable step always breaks a run. */
internal fun workRows(parts: List<ContentPart>, state: ChatState): List<WorkRow> = buildList<WorkRow> {
    var previous: CompletedOperation? = null
    parts.forEachIndexed { index, part ->
        val operation = completedOperation(part, state)
        if (operation != null && operation == previous) {
            val row = last()
            this[lastIndex] = row.copy(size = row.size + 1)
        } else add(WorkRow(index))
        previous = operation
    }
}
