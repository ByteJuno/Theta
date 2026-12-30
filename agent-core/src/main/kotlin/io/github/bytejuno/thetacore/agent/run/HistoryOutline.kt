package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Role

/** Lightweight full-session outline item retaining only compact previews and a bounded cursor. */
class HistoryOutlineTurn internal constructor(
    val sessionId: String,
    val revision: Long,
    val turnNumber: Int,
    val absoluteIndex: Long,
    val userPreview: String,
    val assistantPreview: String,
    val toolCount: Int,
    val hasImages: Boolean,
    internal val contextEnd: HistoryCursor,
)

/** Full-session chronological turn index for a committed history snapshot. */
class HistoryOutline(
    val sessionId: String,
    val revision: Long,
    val totalMessages: Long,
    val turns: List<HistoryOutlineTurn>,
)

private const val OUTLINE_USER_PREVIEW_CHARS = 140
private const val OUTLINE_ASSISTANT_PREVIEW_CHARS = 200
private const val OUTLINE_CONTEXT_WINDOW_MARGIN = 12

// Android's \s uses Unicode White_Space (separators + NEL + ASCII whitespace),
// unlike the default JVM regex. Part trimming uses Kotlin isWhitespace on both.
private val outlineUnicodeWhitespace = Regex("\\s").matches("\u00a0")
private fun Char.isOutlineSpace(): Boolean = this == ' ' || this in '\t'..'\r' ||
    (outlineUnicodeWhitespace && (this == '\u0085' || Character.isSpaceChar(this)))

internal fun outlinePreview(texts: Sequence<String>, maxChars: Int): String {
    val out = StringBuilder(maxChars)
    for (text in texts) {
        var i = text.indexOfFirst { !it.isWhitespace() }
        if (i < 0) continue
        val last = text.indexOfLast { !it.isWhitespace() }
        // The separator between nonblank parts participates in the same whitespace run.
        if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
        while (i <= last && out.length < maxChars) {
            val c = text[i++]
            if (c.isOutlineSpace()) {
                if (out.lastOrNull() != ' ') out.append(' ')
            } else {
                if (out.length == maxChars - 1 && c.isHighSurrogate() && i <= last && text[i].isLowSurrogate()) {
                    return out.toString()
                }
                out.append(c)
            }
        }
        if (out.length == maxChars) break
    }
    return out.toString()
}

private class OutlineTurnDraft(
    val absoluteIndex: Long,
    val userPreview: String,
    val assistantPreview: String,
    val toolCount: Int,
    val hasImages: Boolean,
    val contextEnd: HistoryCursor,
)

/** Walk the verified history chain newest first and build a compact chronological turn outline. */
fun SqliteRunHistory.readOutline(checkCancelled: () -> Unit = {}): HistoryOutline {
    val head = searchBoundary()
    val drafts = mutableListOf<OutlineTurnDraft>()
    val context = ArrayDeque<HistoryCursor>()
    var boundary: HistoryCursor? = head
    var pendingToolCount = 0
    var pendingAssistantPreview = ""

    while (boundary != null && boundary.revision > 0) {
        checkCancelled()
        val current = boundary
        val page = searchBatch(current)
        context.addLast(current)
        while (context.first().messageCount - current.messageCount > OUTLINE_CONTEXT_WINDOW_MARGIN) {
            context.removeFirst()
        }
        for (index in page.messages.indices.reversed()) {
            checkCancelled()
            val message = page.messages[index]
            if (message.taskEventId != null) continue
            when (message.role) {
                Role.ASSISTANT -> {
                    pendingToolCount += message.parts.count { it is ContentPart.ToolCall }
                    if (pendingAssistantPreview.isEmpty()) {
                        val lastText = message.parts.lastOrNull { it is ContentPart.Text && it.text.isNotBlank() }
                        if (lastText is ContentPart.Text) {
                            pendingAssistantPreview = outlinePreview(sequenceOf(lastText.text), OUTLINE_ASSISTANT_PREVIEW_CHARS)
                        }
                    }
                }
                Role.USER -> {
                    val userText = message.parts.asSequence().filterIsInstance<ContentPart.Text>().map { it.text }
                    val position = current.messageCount - page.messages.size + index
                    drafts += OutlineTurnDraft(
                        absoluteIndex = position,
                        userPreview = outlinePreview(userText, OUTLINE_USER_PREVIEW_CHARS),
                        assistantPreview = pendingAssistantPreview,
                        toolCount = pendingToolCount,
                        hasImages = message.parts.any { it is ContentPart.Media },
                        contextEnd = context.first(),
                    )
                    pendingToolCount = 0
                    pendingAssistantPreview = ""
                }
                else -> Unit
            }
        }
        boundary = page.older
    }
    checkCancelled()
    val ordered = drafts.asReversed()
    val turns = ordered.mapIndexed { idx, draft ->
        HistoryOutlineTurn(
            sessionId = sessionId,
            revision = head.revision,
            turnNumber = idx + 1,
            absoluteIndex = draft.absoluteIndex,
            userPreview = draft.userPreview,
            assistantPreview = draft.assistantPreview,
            toolCount = draft.toolCount,
            hasImages = draft.hasImages,
            contextEnd = draft.contextEnd,
        )
    }
    return HistoryOutline(
        sessionId = sessionId,
        revision = head.revision,
        totalMessages = head.messageCount,
        turns = turns,
    )
}

/** Recheck the target turn against the same committed snapshot and return a reading window containing it. */
fun SqliteRunHistory.readOutlineTurn(turn: HistoryOutlineTurn): HistoryPage {
    require(turn.sessionId == sessionId && turn.revision == revision())
    val span = (turn.contextEnd.messageCount - turn.absoluteIndex).coerceAtLeast(0L)
    val needed = (span.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() + OUTLINE_CONTEXT_WINDOW_MARGIN).coerceIn(40, 200)
    val page = page(turn.contextEnd, needed)
    val index = turn.absoluteIndex - (page.totalMessages - page.messages.size)
    check(index in 0L until page.messages.size.toLong() && page.messages[index.toInt()].role == Role.USER)
    check(turn.revision == revision())
    return page
}
