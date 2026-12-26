package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*

/** Request view only. Count recent results individually, including parallel calls. */
internal fun trimContextTools(messages: List<Message>, maxChars: Int, keepRecent: Int): List<Message> {
    if (maxChars <= 0) return messages
    var recent = keepRecent.coerceAtLeast(0)
    var view: MutableList<Message>? = null
    for (i in messages.indices.reversed()) {
        val source = messages[i]
        if (source.role != Role.TOOL) continue
        var parts: Array<ContentPart>? = null
        for (j in source.parts.indices.reversed()) {
            val result = source.parts[j] as? ContentPart.ToolResult ?: continue
            if (recent > 0) {
                recent--
                continue
            }
            if (result.text.length <= maxChars || result.replay != null) continue
            val trimmed = result.trimText(maxChars) ?: continue
            if (parts == null) parts = source.parts.toTypedArray()
            parts[j] = trimmed
        }
        if (parts != null) {
            if (view == null) view = messages.toMutableList()
            view[i] = message(source.role, *parts, cacheBreakpoint = source.cacheBreakpoint,
                taskEventId = source.taskEventId)
        }
    }
    return view ?: messages
}

private fun ContentPart.ToolResult.trimText(limit: Int): ContentPart.ToolResult? {
    // The protocol joins text children with newlines. Reserve those and one marker
    // per nonempty child; never discard media or rewrite provider replay payloads.
    val children = content
    val texts = children.filterIsInstance<ContentPart.Text>()
    if (texts.any { it.replay != null } || children.any { it !is ContentPart.Text && it !is ContentPart.Media }) return null
    var remaining = texts.count { it.text.isNotEmpty() }
    var budget = limit - (texts.size - 1)
    if (remaining == 0 || budget < remaining) return null
    val shortened = children.map { child ->
        if (child !is ContentPart.Text || child.text.isEmpty()) return@map child
        remaining--
        val size = minOf(child.text.length, budget - remaining)
        budget -= size
        if (size == child.text.length) child else textPart(child.text.elideMiddle(size))
    }
    return toolResultPart(callId, shortened, isError)
}

private fun String.elideMiddle(limit: Int): String {
    var end = limit / 2
    var start = length - (limit - 1 - end)
    if (end > 0 && this[end - 1].isHighSurrogate()) end--
    if (start < length && this[start].isLowSurrogate()) start++
    return substring(0, end) + "…" + substring(start)
}
