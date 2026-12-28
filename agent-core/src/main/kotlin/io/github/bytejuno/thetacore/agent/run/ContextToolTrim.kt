package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.ModelResultText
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
        if (size == child.text.length) child else textPart(child.text.trimModelEnvelope(size) ?: child.text.elideMiddle(size))
    }
    return toolResultPart(callId, shortened, isError)
}

// The ledger has already JSON-escaped the message, including its optional retrieval footer.
// A blind 50/50 cut can split an escape or a 64-character blob id at the 512-char tier.
// Copy the actual suffix verbatim: never infer a tool name, id or access from tool output.
private val resultHeader = Regex("^\\{\"status\":\"[a-z_]{1,32}\",\"effect\":\"[a-z_]{1,32}\",\"message\":\"")
private const val RAW_RESULT_NOTICE = "\\n[Truncated tool result; full original JSON: blob "

private fun String.trimModelEnvelope(limit: Int): String? {
    if (length > ModelResultText.LIMIT || !endsWith("\"}")) return null
    val first = resultHeader.find(this)?.value?.length ?: return null
    val last = length - 2
    val available = limit - first - 3 // marker, closing quote and brace
    if (available < 0) return null
    val notice = lastIndexOf(RAW_RESULT_NOTICE)
    val reserved = if (notice >= first && last - notice <= available) last - notice else 0
    val left = first + (available - reserved) / 2
    val right = last - (available - (left - first))
    // Advance only over complete encoded units. The host envelope is bounded at 32 KiB.
    var i = first
    var headEnd = first
    while (i < right) {
        i += when {
            this[i] == '\\' -> if (this[i + 1] == 'u') 6 else 2
            this[i].isHighSurrogate() -> 2
            else -> 1
        }
        if (i <= left) headEnd = i
    }
    if (i > last) return null
    return substring(0, headEnd) + "…" + substring(i)
}

private fun String.elideMiddle(limit: Int): String {
    var end = limit / 2
    var start = length - (limit - 1 - end)
    if (end > 0 && this[end - 1].isHighSurrogate()) end--
    if (start < length && this[start].isLowSurrogate()) start++
    return substring(0, end) + "…" + substring(start)
}
