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
private val OUTLINE_WHITESPACE = Regex("\\s+")

private fun clipPreview(raw: String, maxChars: Int): String {
    val collapsed = raw.trim().replace(OUTLINE_WHITESPACE, " ")
    if (collapsed.length <= maxChars) return collapsed
    var end = maxChars
    if (end > 0 && end < collapsed.length && collapsed[end].isLowSurrogate() && collapsed[end - 1].isHighSurrogate()) {
        end -= 1
    }
    return collapsed.substring(0, end)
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
                        val lastText = message.parts
                            .filterIsInstance<ContentPart.Text>()
                            .map { it.text.trim() }
                            .lastOrNull { it.isNotEmpty() }
                        if (!lastText.isNullOrEmpty()) {
                            pendingAssistantPreview = clipPreview(lastText, OUTLINE_ASSISTANT_PREVIEW_CHARS)
                        }
                    }
                }
                Role.USER -> {
                    val userText = message.parts
                        .filterIsInstance<ContentPart.Text>()
                        .map { it.text.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString(" ")
                    val position = current.messageCount - page.messages.size + index
                    drafts += OutlineTurnDraft(
                        absoluteIndex = position,
                        userPreview = clipPreview(userText, OUTLINE_USER_PREVIEW_CHARS),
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
