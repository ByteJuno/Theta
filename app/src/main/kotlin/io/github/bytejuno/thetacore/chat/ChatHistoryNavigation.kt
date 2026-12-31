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
private fun InvocationRecord.isObservationFrame(state: ChatState): Boolean {
    if (input.definition?.builtinToolKey != "host/screen_observe" || input.sessionId != state.sessionId ||
        effectiveRisk != Risk.READ || !isTimelineSuccess() || restartRequired ||
        instance?.state != InstanceState.EXIT_CONFIRMED || callId in state.recoveries || callId in state.toolInputs) return false
    val outcome = result ?: return false
    val output = outcome.output ?: return false
    return outcome.effect == Effect.NONE && !outcome.inconsistentRead && output.warning == null &&
        output.media.singleOrNull()?.mimeType == "image/jpeg" && evidence.none { it.outcome?.effect == Effect.UNKNOWN }
}

// Deliverables have their own viewers or actions. Keep those cards at their original positions.
private fun Message.standalone(state: ChatState): Boolean = role != Role.ASSISTANT || parts.any { part ->
    when (part) {
        is ContentPart.Media -> true
        is ContentPart.ToolCall -> {
            val record = state.records[part.binding.callId]
            record?.input?.definition?.toolKey == IMAGE_TOOL_KEY ||
                record?.input?.definition?.builtinToolKey == BUILTIN_SUBAGENT_KEY ||
                (record != null && !record.result?.output?.media.isNullOrEmpty() && !record.isObservationFrame(state))
        }
        else -> false
    }
}

// A standalone viewer splits the layout, not necessarily the run. Walk backwards once
// from each turn's final reply; never move a card or infer recovery across a split.
private fun answeredBeforeCards(indices: List<Int>, state: ChatState, revealIndex: Int?): BooleanArray {
    val answers = BooleanArray(indices.size)
    var atEnd = true
    var answered = false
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
            run = null
            answered = message.hasAnswerBody() && (position != indices.lastIndex || state.showingOlder ||
                (!state.active && !state.interruptedTurn))
        }
        if (index == revealIndex) answered = false
        if (!answered) continue
        for (part in message.parts) {
            if (part !is ContentPart.ToolCall) continue
            val input = state.records[part.binding.callId]?.input
            if (input == null || input.sessionId != state.sessionId || (run != null && input.runId != run)) {
                answered = false
                break
            }
            run = input.runId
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
): List<ReadingTimelineEntry> = buildList {
    // Plugins need the original part and its message. History search needs an exact lazy-list
    // target, even for a note that would otherwise be inside a collapsed run.
    fun standalone(index: Int): Boolean = !compactThinking || index == revealIndex ||
        state.messages[index].standalone(state)
    val answeredAcrossCards by lazy(LazyThreadSafetyMode.NONE) { answeredBeforeCards(indices, state, revealIndex) }
    var cursor = 0
    while (cursor < indices.size) {
        val first = indices[cursor]
        val head = state.messages[first]
        if (standalone(first)) {
            if (!qaOnly || head.standalone(state) || head.hasAnswerBody() ||
                head.parts.any { it is ContentPart.ToolCall && !it.canFoldInHistory(state) }) {
                add(ReadingTimelineEntry.Single(first, head.role))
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
