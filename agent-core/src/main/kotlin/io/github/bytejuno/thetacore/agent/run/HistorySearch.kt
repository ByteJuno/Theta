package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Role

/** The cursor retains a little following context without keeping decoded messages alive. */
class HistoryMatch internal constructor(
    val sessionId: String,
    val revision: Long,
    val absoluteIndex: Long,
    val role: Role,
    val excerpt: String,
    val start: Int,
    val end: Int,
    internal val contextEnd: HistoryCursor,
)

class HistoryMatches(val items: List<HistoryMatch>, val truncated: Boolean)

/** Walk the verified chain newest first. Keep only short excerpts from matching messages. */
fun SqliteRunHistory.searchMessages(
    query: String,
    limit: Int = 100,
    checkCancelled: () -> Unit = {},
): HistoryMatches = findMessages(query, limit, true, checkCancelled)

internal fun SqliteRunHistory.findMessages(query: String, limit: Int, detectMore: Boolean,
    checkCancelled: () -> Unit): HistoryMatches {
    val needle = query.trim()
    require(needle.length in 1..512 && limit in 1..200)
    val head = searchBoundary()
    val hits = mutableListOf<HistoryMatch>()
    val context = ArrayDeque<HistoryCursor>()
    var boundary: HistoryCursor? = head
    while (boundary != null && boundary.revision > 0) {
        checkCancelled()
        val current = boundary
        val page = searchBatch(current)
        context.addLast(current)
        while (context.first().messageCount - current.messageCount > 12) context.removeFirst()
        for (index in page.messages.indices.reversed()) {
            checkCancelled()
            val message = page.messages[index]
            if (message.taskEventId != null) continue
            if (message.role != Role.USER && message.role != Role.ASSISTANT) continue
            for (part in message.parts) {
                if (part !is ContentPart.Text) continue
                val text = part.text
                val match = text.indexOf(needle, ignoreCase = true)
                if (match < 0) continue
                if (hits.size == limit) return HistoryMatches(hits, true)
                // Avoid replacing just the first or last letters of a short sentence with an ellipsis.
                val from = if (match <= 36) 0 else (match - 26).let { if (text[it].isLowSurrogate()) it - 1 else it }
                val end = match + needle.length
                val to = if (text.length - end <= 74) text.length else (end + 64).let {
                    if (text[it].isLowSurrogate()) it + 1 else it
                }
                val prefix = if (from > 0) "…" else ""
                val excerpt = prefix + text.substring(from, to) + if (to < text.length) "…" else ""
                val start = prefix.length + match - from
                val position = current.messageCount - page.messages.size + index
                hits += HistoryMatch(sessionId, head.revision, position, message.role, excerpt,
                    start, start + needle.length, context.first())
                if (!detectMore && hits.size == limit) return HistoryMatches(hits, false)
                break
            }
        }
        boundary = page.older
    }
    checkCancelled()
    return HistoryMatches(hits, false)
}

/** Recheck the target against the same committed snapshot before revealing it. */
fun SqliteRunHistory.readMatch(hit: HistoryMatch): HistoryPage {
    require(hit.sessionId == sessionId && hit.revision == revision())
    val page = page(hit.contextEnd, 40)
    val index = hit.absoluteIndex - (page.totalMessages - page.messages.size)
    check(index in 0L until page.messages.size.toLong() && page.messages[index.toInt()].role == hit.role)
    check(hit.revision == revision())
    return page
}
