package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.Effect
import io.github.bytejuno.thetacore.agent.ledger.InstanceState
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Risk
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY
import io.github.bytejuno.thetacore.agent.protocol.*

internal fun thoughtPreview(summary: String): String = summary.lineSequence()
    .firstOrNull { it.isNotBlank() }.orEmpty().trim().take(180).dropLastWhile { it.isHighSurrogate() }
    .removePrefix("### ").removePrefix("## ").removePrefix("# ").replace("**", "").replace("__", "").trim()

internal const val LONG_USER_TEXT_CHARS = 420
internal const val LONG_USER_TEXT_LINES = 8

internal fun needsUserPreview(text: String): Boolean =
    text.length > LONG_USER_TEXT_CHARS || text.count { it == '\n' } >= LONG_USER_TEXT_LINES

internal fun clipLongUserText(text: String): String {
    val clipped = text.take(320).lineSequence().take(6).joinToString("\n")
    return clipped.dropLastWhile { it.isHighSurrogate() } + "…"
}

internal sealed interface ReadingTimelineEntry {
    val role: Role
    fun stableKey(messageOffset: Long): Long
    fun containsMessageIndex(index: Int): Boolean

    data class Single(
        val messageIndex: Int,
        override val role: Role,
        val reasoningInProcess: Boolean = false,
        val mixedWork: List<IntRange> = emptyList(),
    ) : ReadingTimelineEntry {
        override fun stableKey(messageOffset: Long): Long = (messageOffset + messageIndex) * 2L
        override fun containsMessageIndex(index: Int): Boolean = messageIndex == index
    }

    data class WorkGroup(
        val messageIndices: List<Int>,
        val answerReasoningIndex: Int? = null,
        val keepOpen: Boolean = false,
        val hasAnswer: Boolean = false,
        val recovered: Set<String> = emptySet(),
    ) : ReadingTimelineEntry {
        override val role: Role get() = Role.ASSISTANT
        override fun stableKey(messageOffset: Long): Long = (messageOffset + messageIndices.first()) * 2L + 1L
        override fun containsMessageIndex(index: Int): Boolean = index != answerReasoningIndex && index in messageIndices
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

internal val ChatState.interruptedTurn: Boolean
    get() = pending || checkpoint != null || reconciliation != null || error != null ||
        result?.state == RunState.PAUSED || result?.state == RunState.FAILED ||
        notice == R.string.chat_stopped || notice == R.string.chat_paused || notice == R.string.chat_model_failed

internal fun Message.hasAnswerBody(): Boolean = role == Role.ASSISTANT &&
    parts.none { it is ContentPart.ToolCall } &&
    parts.any { it is ContentPart.Media || (it is ContentPart.Text && it.text.isNotBlank()) }

// A screenshot used for grounding is not a generated deliverable. Keep the entire assistant
// step on the rail, but retain the existing media guards against repeat folding and Q&A omission.
internal fun InvocationRecord.isObservationFrame(state: ChatState): Boolean =
    input.sessionId == state.sessionId && callId !in state.recoveries && callId !in state.toolInputs && hasScreenFrame()

internal fun InvocationRecord.hasScreenFrame(): Boolean {
    if (!isScreenFrameTool(input.definition?.builtinToolKey) || effectiveRisk != Risk.READ ||
        !isTimelineSuccess() || restartRequired || instance?.state != InstanceState.EXIT_CONFIRMED) return false
    val outcome = result ?: return false
    val output = outcome.output ?: return false
    return outcome.effect == Effect.NONE && !outcome.inconsistentRead && output.warning == null &&
        output.media.singleOrNull()?.mimeType == "image/jpeg" && evidence.none { it.outcome?.effect == Effect.UNKNOWN }
}

// Deliverables have their own viewers or actions. Keep those cards at their original positions.
private fun Message.standalone(state: ChatState): Boolean = role != Role.ASSISTANT || parts.any { it.isViewer(state) }

private fun ContentPart.isViewer(state: ChatState): Boolean =
    when (this) {
        is ContentPart.Media -> true
        is ContentPart.ToolCall -> {
            val record = state.records[binding.callId]
            record?.input?.definition?.toolKey == IMAGE_TOOL_KEY ||
                record?.input?.definition?.builtinToolKey == BUILTIN_SUBAGENT_KEY ||
                (record != null && !record.result?.output?.media.isNullOrEmpty() && !record.isObservationFrame(state))
        }
        else -> false
    }

// Parallel calls can put a preview and ordinary work in the same message. Only fold
// contiguous runs containing completed calls. Leave viewers and their captions in place.
private fun Message.mixedWork(state: ChatState): List<IntRange> = buildList {
    var start = 0
    var hasCall = false
    for ((index, part) in parts.withIndex()) {
        val viewer = part.isViewer(state)
        if (part is ContentPart.ToolCall) {
            val id = part.binding.callId
            val row = state.records[id] ?: return emptyList()
            if (!row.state.terminal || row.pending != null || row.recoveryPending || row.needsTimelineReview() ||
                id in state.toolInputs || id in state.recoveries) return emptyList()
            // Match ordinary timelines. Count a settled failure, never present it as a success.
            if (!viewer && row.isTimelineSuccess() && !part.canFoldInHistory(state) && !row.isObservationFrame(state)) {
                return emptyList()
            }
        }
        if (viewer) {
            if (hasCall) add(start until index)
            start = index + 1
            hasCall = false
        } else if (part is ContentPart.ToolCall) hasCall = true
    }
    if (hasCall) add(start until parts.size)
}

// A standalone viewer splits the layout, not necessarily the run. Walk backwards once
// from each turn's final reply; never move a card or infer recovery across a split.
private fun answeredBeforeCards(
    indices: List<Int>, state: ChatState, revealIndex: Int?, streamingReply: Boolean,
): BooleanArray {
    val answers = BooleanArray(indices.size)
    var atEnd = true
    var answered = false
    var live = false
    var run: String? = null
    for (position in indices.indices.reversed()) {
        val index = indices[position]
        val message = state.messages[index]
        if (message.role != Role.ASSISTANT) {
            atEnd = true
            continue
        }
        if (atEnd) {
            atEnd = false
            // The visible stream has no stored message index yet. It can only answer the
            // last turn, and must not reach past a different run or an unsettled viewer.
            // A non-streaming reply can also reach disk before the run becomes idle.
            // Require a matching run for this path. A media preview alone is not a reply.
            val storedText = state.timelineTiming != null && message.hasAnswerBody() &&
                message.parts.any { it is ContentPart.Text && it.text.isNotBlank() }
            live = position == indices.lastIndex && (streamingReply || storedText) && state.active &&
                !state.showingOlder && !state.interruptedTurn
            run = if (live) state.timelineTiming?.runId else null
            answered = live || (message.hasAnswerBody() && (position != indices.lastIndex || state.showingOlder ||
                (!state.active && !state.interruptedTurn)))
        }
        if (index == revealIndex) answered = false
        if (!answered) continue
        for (part in message.parts) {
            if (part !is ContentPart.ToolCall) continue
            val id = part.binding.callId
            val row = state.records[id]
            if (row == null || row.input.sessionId != state.sessionId || (run != null && row.input.runId != run) ||
                (live && (!row.state.terminal || row.pending != null || row.recoveryPending || row.restartRequired ||
                    id in state.recoveries || id in state.toolInputs))) {
                answered = false
                break
            }
            run = row.input.runId
        }
        answers[position] = answered
    }
    return answers
}

/** Project assistant runs without rewriting messages. A split reply still owns its original index. */
internal fun buildTimelineEntries(
    indices: List<Int>,
    state: ChatState,
    qaOnly: Boolean = false,
    compactThinking: Boolean = true,
    revealIndex: Int? = null,
    streamingReply: Boolean = false,
): List<ReadingTimelineEntry> = buildList {
    // Search needs an exact lazy-list target even for a note inside a collapsed run.
    fun standalone(index: Int): Boolean = !compactThinking || index == revealIndex ||
        state.messages[index].standalone(state)
    val answeredAcrossCards by lazy(LazyThreadSafetyMode.NONE) {
        answeredBeforeCards(indices, state, revealIndex, streamingReply)
    }
    var cursor = 0
    while (cursor < indices.size) {
        val first = indices[cursor]
        val head = state.messages[first]
        if (standalone(first)) {
            if (!qaOnly || head.standalone(state) || head.hasAnswerBody() ||
                head.parts.any { it is ContentPart.ToolCall && !it.canFoldInHistory(state) }) {
                val mixed = if (compactThinking && head.role == Role.ASSISTANT &&
                    head.parts.any { it is ContentPart.ToolCall } && answeredAcrossCards[cursor]) {
                    head.mixedWork(state)
                } else emptyList()
                add(ReadingTimelineEntry.Single(first, head.role, mixedWork = mixed))
            }
            cursor++
            continue
        }
        val start = cursor
        var runId: String? = null
        while (cursor < indices.size) {
            val message = state.messages[indices[cursor]]
            if (standalone(indices[cursor])) break
            val nextRun = message.parts.filterIsInstance<ContentPart.ToolCall>()
                .firstNotNullOfOrNull { state.records[it.binding.callId]?.input?.runId }
            if (runId != null && nextRun != null && runId != nextRun) break
            if (nextRun != null) runId = nextRun
            cursor++
        }
        val last = indices[cursor - 1]
        val latest = cursor == indices.size && !state.showingOlder
        // Render the latest readable reply at full width even before the run closes.
        // If a tool follows it, it naturally moves back into the process on the next update.
        val answer = last.takeIf { state.messages[it].hasAnswerBody() }
        val hasReply = answer != null || (cursor < indices.size && state.messages[indices[cursor]].role == Role.ASSISTANT &&
            standalone(indices[cursor]) && answeredAcrossCards[start])
        val process = indices.subList(start, if (answer == null) cursor else cursor - 1)
        val unfinished = latest && (state.interruptedTurn || state.active)
        val recovered = if (answer != null && !unfinished) recoveredReads(process.flatMap { index ->
            state.messages[index].parts.filterIsInstance<ContentPart.ToolCall>()
        }, state) else emptySet()
        // Determine the answer before filtering. A successful tool hidden in Q&A must never
        // promote an earlier progress note to a second answer, nor hide a pending sibling.
        val work = if (!qaOnly) process else process.filter { index ->
            val message = state.messages[index]
            message.parts.any { it is ContentPart.ToolCall && it.binding.callId !in recovered && !it.canFoldInHistory(state) } ||
                (!hasReply && message.hasAnswerBody())
        }
        val thoughts = if (qaOnly || answer == null) 0 else state.messages[answer].parts.count {
            it is ContentPart.Reasoning && it.isTimelineContent()
        }
        val split = thoughts > 0 && (work.isNotEmpty() || thoughts > 1)
        if (work.isNotEmpty() || split) {
            // Without a final reply, preserve the only readable narration even after a restart.
            val narration = !hasReply && work.any { i ->
                state.messages[i].parts.any { it is ContentPart.Text && it.text.isNotBlank() }
            }
            add(ReadingTimelineEntry.WorkGroup(
                messageIndices = work.ifEmpty { listOf(last) },
                answerReasoningIndex = answer.takeIf { split },
                keepOpen = (unfinished && (!hasReply || state.interruptedTurn)) || narration || (qaOnly && !hasReply),
                hasAnswer = hasReply,
                recovered = recovered,
            ))
        }
        if (answer != null) add(ReadingTimelineEntry.Single(answer, Role.ASSISTANT, reasoningInProcess = split))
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
