package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.protocol.*

internal const val LONG_USER_TEXT_CHARS = 420
internal const val LONG_USER_TEXT_LINES = 8

internal fun isLongUserMessage(message: Message): Boolean {
    if (message.role != Role.USER) return false
    return message.parts.filterIsInstance<ContentPart.Text>().any { text ->
        text.text.length > LONG_USER_TEXT_CHARS || text.text.count { it == '\n' } >= LONG_USER_TEXT_LINES
    }
}

internal fun clipLongUserText(text: String): String {
    val lines = text.lines()
    val clipped = if (lines.size > 6) lines.take(6).joinToString("\n") else text
    return if (clipped.length > 320) clipped.take(320) + "…" else "$clipped…"
}

internal sealed interface ReadingTimelineEntry {
    val role: Role
    fun stableKey(messageOffset: Long): Long
    fun containsMessageIndex(index: Int): Boolean

    data class Single(val messageIndex: Int, override val role: Role) : ReadingTimelineEntry {
        override fun stableKey(messageOffset: Long): Long = (messageOffset + messageIndex) * 2L
        override fun containsMessageIndex(index: Int): Boolean = messageIndex == index
    }

    data class CompletedToolGroup(val messageIndices: List<Int>, val toolCount: Int) : ReadingTimelineEntry {
        override val role: Role get() = Role.ASSISTANT
        override fun stableKey(messageOffset: Long): Long = (messageOffset + messageIndices.first()) * 2L + 1L
        override fun containsMessageIndex(index: Int): Boolean = index in messageIndices
    }

    data class WorkGroup(val messageIndices: List<Int>) : ReadingTimelineEntry {
        override val role: Role get() = Role.ASSISTANT
        override fun stableKey(messageOffset: Long): Long = (messageOffset + messageIndices.first()) * 2L + 1L
        override fun containsMessageIndex(index: Int): Boolean = index in messageIndices
    }
}

internal data class ConversationTurnSummary(
    val turnNumber: Int,
    val messageIndex: Int,
    val absoluteIndex: Long,
    val userPreview: String,
    val assistantPreview: String,
    val toolCount: Int,
    val hasImages: Boolean,
    val searchableText: String,
    val outlineTurn: io.github.bytejuno.thetacore.agent.run.HistoryOutlineTurn? = null,
)

internal fun io.github.bytejuno.thetacore.agent.run.HistoryOutlineTurn.toConversationTurnSummary(): ConversationTurnSummary =
    ConversationTurnSummary(
        turnNumber = turnNumber,
        messageIndex = -1,
        absoluteIndex = absoluteIndex,
        userPreview = userPreview,
        assistantPreview = assistantPreview,
        toolCount = toolCount,
        hasImages = hasImages,
        searchableText = "$userPreview\n$assistantPreview",
        outlineTurn = this,
    )

internal fun resolveCurrentTurnNumber(
    turns: List<ConversationTurnSummary>,
    visibleAbsoluteIndex: Long?,
): Int? {
    if (turns.isEmpty() || visibleAbsoluteIndex == null) return null
    return turns.lastOrNull { it.absoluteIndex <= visibleAbsoluteIndex }?.turnNumber
        ?: turns.first().turnNumber
}

private fun isCollapsibleCompletedToolMessage(message: Message, state: ChatState): Boolean {
    if (message.role != Role.ASSISTANT) return false
    val timelineParts = message.parts.filter(ContentPart::isTimelineContent)
    if (timelineParts.isEmpty()) return false
    if (timelineParts.any { it !is ContentPart.ToolCall && it !is ContentPart.Reasoning }) return false
    val toolCalls = timelineParts.filterIsInstance<ContentPart.ToolCall>()
    if (toolCalls.isEmpty()) return false
    return toolCalls.all { call ->
        val record = state.records[call.binding.callId]
        record != null &&
            record.state == Status.SUCCEEDED &&
            !forceToolExpanded(record, state.toolInputs[call.binding.callId] != null) &&
            state.recoveries[call.binding.callId] == null &&
            record.input.definition?.toolKey != IMAGE_TOOL_KEY
    }
}

private fun isHiddenInQaOnlyMode(entry: ReadingTimelineEntry, state: ChatState): Boolean = when (entry) {
    is ReadingTimelineEntry.WorkGroup -> entry.messageIndices.all {
        isHiddenInQaOnlyMode(ReadingTimelineEntry.Single(it, Role.ASSISTANT), state)
    }
    is ReadingTimelineEntry.CompletedToolGroup -> true
    is ReadingTimelineEntry.Single -> {
        val message = state.messages[entry.messageIndex]
        if (message.role != Role.ASSISTANT) false
        else {
            val hasFinalReply = message.parts.any {
                (it is ContentPart.Text && it.text.isNotBlank()) || it is ContentPart.Media
            }
            if (hasFinalReply) false
            else {
                val toolCalls = message.parts.filterIsInstance<ContentPart.ToolCall>()
                toolCalls.all { call ->
                    val record = state.records[call.binding.callId]
                    record != null &&
                        record.state == Status.SUCCEEDED &&
                        !forceToolExpanded(record, state.toolInputs[call.binding.callId] != null) &&
                        state.recoveries[call.binding.callId] == null &&
                        record.input.definition?.toolKey != IMAGE_TOOL_KEY
                }
            }
        }
    }
}

internal fun buildTimelineEntries(
    visibleIndices: List<Int>,
    state: ChatState,
    qaOnly: Boolean = false,
    compactThinking: Boolean = false,
): List<ReadingTimelineEntry> {
    if (compactThinking) return buildCompactTimeline(visibleIndices, state, qaOnly)
    val raw = buildList {
        var cursor = 0
        while (cursor < visibleIndices.size) {
            val start = cursor
            var tools = 0
            while (cursor < visibleIndices.size && isCollapsibleCompletedToolMessage(state.messages[visibleIndices[cursor]], state)) {
                tools += state.messages[visibleIndices[cursor]].parts.count { it is ContentPart.ToolCall }
                cursor++
            }
            val runLen = cursor - start
            if (runLen >= 2) {
                add(ReadingTimelineEntry.CompletedToolGroup(visibleIndices.subList(start, cursor), tools))
            } else if (runLen == 1) {
                val idx = visibleIndices[start]
                add(ReadingTimelineEntry.Single(idx, state.messages[idx].role))
            } else {
                val idx = visibleIndices[cursor]
                add(ReadingTimelineEntry.Single(idx, state.messages[idx].role))
                cursor++
            }
        }
    }
    return if (!qaOnly) raw else raw.filterNot { isHiddenInQaOnlyMode(it, state) }
}

private fun compactWorkMessage(message: Message, state: ChatState): Boolean {
    if (message.role != Role.ASSISTANT) return false
    val parts = message.parts.filter(ContentPart::isTimelineContent)
    if (parts.isEmpty() || parts.any { it is ContentPart.Media }) return false
    val calls = parts.filterIsInstance<ContentPart.ToolCall>()
    // Media results must keep the standalone image viewer. All other tool calls (including
    // mixed narration + tool call turns) fold cleanly into the unified work timeline.
    if (calls.any { call -> state.records[call.binding.callId]?.input?.definition?.toolKey == IMAGE_TOOL_KEY }) {
        return false
    }
    return calls.isNotEmpty() || parts.all { it is ContentPart.Reasoning }
}

private fun buildCompactTimeline(indices: List<Int>, state: ChatState, qaOnly: Boolean): List<ReadingTimelineEntry> {
    // Filter before grouping: Q&A must never reveal reasoning hidden behind a failed sibling.
    val visible = if (!qaOnly) indices else indices.filterNot { index ->
        isHiddenInQaOnlyMode(ReadingTimelineEntry.Single(index, state.messages[index].role), state)
    }
    return buildList {
        var cursor = 0
        while (cursor < visible.size) {
            val start = cursor
            var runId: String? = null
            while (cursor < visible.size) {
                val message = state.messages[visible[cursor]]
                if (!compactWorkMessage(message, state)) {
                    // Only bridge short assistant notes between two calls from the same run.
                    // Never absorb a final answer, a user turn, media or an actionable mixed message.
                    if (qaOnly || runId == null || message.role != Role.ASSISTANT || cursor + 1 >= visible.size) break
                    val note = message.parts.filter(ContentPart::isTimelineContent).singleOrNull() as? ContentPart.Text ?: break
                    if (note.text.length > 240) break
                    val next = state.messages[visible[cursor + 1]]
                    if (!compactWorkMessage(next, state) || next.parts.filterIsInstance<ContentPart.ToolCall>()
                            .none { state.records[it.binding.callId]?.input?.runId == runId }) break
                } else {
                    val nextRun = message.parts.filterIsInstance<ContentPart.ToolCall>()
                        .firstNotNullOfOrNull { state.records[it.binding.callId]?.input?.runId }
                    if (runId != null && nextRun != null && runId != nextRun) break
                    if (nextRun != null) runId = nextRun
                }
                cursor++
            }
            val run = visible.subList(start, cursor)
            val parts = run.flatMap { state.messages[it].parts }.filter(ContentPart::isTimelineContent)
            if (parts.size >= 2 || parts.any { it is ContentPart.ToolCall }) {
                add(ReadingTimelineEntry.WorkGroup(run.toList()))
            } else if (run.isNotEmpty()) add(ReadingTimelineEntry.Single(run.first(), Role.ASSISTANT))
            else {
                val index = visible[cursor++]
                add(ReadingTimelineEntry.Single(index, state.messages[index].role))
            }
        }
    }
}

internal fun buildConversationTurns(
    messages: List<Message>,
    messageOffset: Long,
): List<ConversationTurnSummary> {
    val turns = mutableListOf<ConversationTurnSummary>()
    var i = 0
    while (i < messages.size) {
        val m = messages[i]
        if (m.taskEventId != null || m.role != Role.USER) {
            i++
            continue
        }
        val userTexts = m.parts.filterIsInstance<ContentPart.Text>().map { it.text.trim() }.filter { it.isNotEmpty() }
        val userFull = userTexts.joinToString(" ")
        val hasImages = m.parts.any { it is ContentPart.Media }
        val userPreview = userFull.replace(Regex("\\s+"), " ").take(120)

        var j = i + 1
        var toolCount = 0
        val assistantTexts = mutableListOf<String>()
        while (j < messages.size && (messages[j].role != Role.USER || messages[j].taskEventId != null)) {
            val next = messages[j]
            if (next.role == Role.ASSISTANT) {
                toolCount += next.parts.count { it is ContentPart.ToolCall }
                next.parts.filterIsInstance<ContentPart.Text>()
                    .map { it.text.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { assistantTexts += it }
            }
            j++
        }
        val assistantFull = assistantTexts.joinToString(" ")
        val assistantPreview = assistantTexts.lastOrNull()
            ?.replace(Regex("\\s+"), " ")
            ?.take(200)
            .orEmpty()

        turns += ConversationTurnSummary(
            turnNumber = turns.size + 1,
            messageIndex = i,
            absoluteIndex = messageOffset + i,
            userPreview = userPreview,
            assistantPreview = assistantPreview,
            toolCount = toolCount,
            hasImages = hasImages,
            searchableText = "$userFull\n$assistantFull",
        )
        i = j
    }
    return turns
}

internal fun filterConversationTurns(
    turns: List<ConversationTurnSummary>,
    query: String,
): List<ConversationTurnSummary> {
    val needle = query.trim()
    if (needle.isEmpty()) return turns
    return turns.filter { it.searchableText.contains(needle, ignoreCase = true) }
}
