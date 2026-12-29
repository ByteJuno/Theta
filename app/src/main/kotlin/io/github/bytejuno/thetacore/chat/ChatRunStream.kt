package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.ModelEvent

internal data class ChatStreamFrame(val text: String = "", val reasoning: String = "")

/**
 * Ephemeral presentation state for exactly one run; never a durable transcript.
 * Requests are delivered serially by AgentRunLoop. Retired IDs fence delayed callbacks;
 * close is irreversible, so cleanup cannot be undone by a late provider event.
 * All mutable data shares one lock. No external callbacks run while holding it.
 */
internal class ChatRunStream {
    private val lock = Any()
    private var lastFrame: ChatStreamFrame? = null
    private val preview = PreviewTail(MAX_PREVIEW_CHARS)
    private val liveReasoning = PreviewTail(MAX_REASONING_CHARS)
    private val thoughtTail = StringBuilder()
    private val retiredRequests = hashSetOf<String>()
    private var requestId: String? = null
    private var closed = false

    val liveThought: String
        get() = synchronized(lock) { thoughtTail.visibleTail() }

    // Both fields belong to the same request. Reuse immutable strings between deltas.
    fun frame(): ChatStreamFrame = synchronized(lock) {
        lastFrame ?: ChatStreamFrame(preview.snapshot(), liveReasoning.snapshot()).also { lastFrame = it }
    }

    fun previewText(): String = synchronized(lock) { preview.snapshot() }
    fun liveReasoningText(): String = synchronized(lock) { liveReasoning.snapshot() }

    /** Returns an updated live tail, including an empty reset, or null for no change. */
    fun observe(id: String, event: ModelEvent): String? = synchronized(lock) {
        if (closed || id in retiredRequests) return@synchronized null
        val changedRequest = requestId != id
        if (changedRequest) {
            requestId?.let(retiredRequests::add)
            requestId = id
            clearBuffers()
        }
        when (event) {
            is ModelEvent.TextDelta -> {
                lastFrame = null
                liveReasoning.clear()
                preview.append(event.text)
                appendThoughtTail(thoughtTail, event.text)
            }
            is ModelEvent.ReasoningDelta -> {
                lastFrame = null
                liveReasoning.append(event.text)
                appendThoughtTail(thoughtTail, event.text)
            }
            is ModelEvent.Finished, is ModelEvent.Failed -> {
                retiredRequests.add(id)
                clearBuffers()
                ""
            }
            else -> if (changedRequest) "" else null
        }
    }

    fun close() = synchronized(lock) {
        closed = true
        requestId = null
        retiredRequests.clear()
        clearBuffers()
    }

    private fun clearBuffers() {
        lastFrame = null
        preview.clear()
        liveReasoning.clear()
        thoughtTail.setLength(0)
    }
}

/** Owned by the stream lock. Leave a small amount of slack so a one-character delta
 * after the cap does not shift the entire preview on every callback. */
private class PreviewTail(private val limit: Int) {
    private val buffer = StringBuilder()
    private var cached: String? = ""

    fun append(delta: String) {
        if (delta.isEmpty()) return
        cached = null
        if (delta.length >= limit) {
            buffer.setLength(0)
            buffer.append(delta, delta.length - limit, delta.length)
        } else {
            val overflow = buffer.length + delta.length - limit
            if (overflow >= 4096) buffer.delete(0, overflow)
            buffer.append(delta)
        }
    }

    fun snapshot(): String {
        cached?.let { return it }
        var start = (buffer.length - limit).coerceAtLeast(0)
        if (start < buffer.length && buffer[start].isLowSurrogate()) start++
        // A provider may split one emoji across two callbacks. Wait for its second half.
        val end = if (buffer.length > start && buffer.last().isHighSurrogate()) buffer.length - 1 else buffer.length
        return buffer.substring(start, end).also { cached = it }
    }

    fun clear() {
        buffer.setLength(0)
        cached = ""
    }
}

private const val MAX_PREVIEW_CHARS = 64_000
private const val MAX_REASONING_CHARS = 32_000
private const val MAX_THOUGHT_TAIL_CHARS = 96

private fun StringBuilder.visibleTail(): String =
    if (isNotEmpty() && last().isHighSurrogate()) substring(0, length - 1) else toString()

private fun appendThoughtTail(buffer: StringBuilder, delta: String): String {
    if (delta.isEmpty()) return buffer.visibleTail()
    var lastWasSpace = buffer.isNotEmpty() && buffer[buffer.length - 1] == ' '
    for (ch in delta) {
        if (ch.isWhitespace()) {
            if (!lastWasSpace && buffer.isNotEmpty()) {
                buffer.append(' ')
                lastWasSpace = true
            }
        } else {
            buffer.append(ch)
            lastWasSpace = false
        }
        if (buffer.length > MAX_THOUGHT_TAIL_CHARS) {
            buffer.delete(0, buffer.length - MAX_THOUGHT_TAIL_CHARS)
        }
    }
    while (buffer.isNotEmpty() && (buffer[0] == ' ' || buffer[0].isLowSurrogate())) buffer.deleteCharAt(0)
    return buffer.visibleTail()
}
