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
    private val preview = StringBuilder()
    private val liveReasoning = StringBuilder()
    private val thoughtTail = StringBuilder()
    private val retiredRequests = hashSetOf<String>()
    private var requestId: String? = null
    private var closed = false

    val liveThought: String
        get() = synchronized(lock) { thoughtTail.toString() }

    // Both fields belong to the same request. Reuse immutable strings between deltas.
    fun frame(): ChatStreamFrame = synchronized(lock) {
        lastFrame ?: ChatStreamFrame(preview.toString(), liveReasoning.toString()).also { lastFrame = it }
    }

    fun previewText(): String = synchronized(lock) { preview.toString() }
    fun liveReasoningText(): String = synchronized(lock) { liveReasoning.toString() }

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
                liveReasoning.setLength(0)
                // Keep only the tail without temporarily duplicating an unbounded delta.
                if (event.text.length >= MAX_PREVIEW_CHARS) {
                    preview.setLength(0)
                    preview.append(event.text, event.text.length - MAX_PREVIEW_CHARS, event.text.length)
                } else {
                    val overflow = preview.length + event.text.length - MAX_PREVIEW_CHARS
                    if (overflow > 0) preview.delete(0, overflow)
                    preview.append(event.text)
                }
                appendThoughtTail(thoughtTail, event.text)
            }
            is ModelEvent.ReasoningDelta -> {
                lastFrame = null
                if (event.text.length >= MAX_REASONING_CHARS) {
                    liveReasoning.setLength(0)
                    liveReasoning.append(event.text, event.text.length - MAX_REASONING_CHARS, event.text.length)
                } else {
                    val overflow = liveReasoning.length + event.text.length - MAX_REASONING_CHARS
                    if (overflow > 0) liveReasoning.delete(0, overflow)
                    liveReasoning.append(event.text)
                }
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
        preview.setLength(0)
        liveReasoning.setLength(0)
        thoughtTail.setLength(0)
    }
}

private const val MAX_PREVIEW_CHARS = 64_000
private const val MAX_REASONING_CHARS = 32_000
private const val MAX_THOUGHT_TAIL_CHARS = 96

private fun appendThoughtTail(buffer: StringBuilder, delta: String): String {
    if (delta.isEmpty()) return buffer.toString()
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
    while (buffer.isNotEmpty() && buffer[0] == ' ') buffer.deleteCharAt(0)
    return buffer.toString()
}
