package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*
import java.util.Locale

/** Independent safety ceiling for materialized request views. Provider token admission still runs.
 * Oversized input is never truncated; old history may be summarized, otherwise the run pauses.
 * Atomic legacy transactions above 8 MiB stay on disk and require host action before runtime use.
 */
internal const val MAX_RUNTIME_BATCH_BYTES = 8L * 1024 * 1024
internal class HistoryViewLimitException : IllegalStateException("History transaction exceeds runtime memory budget; original history retained")

/** Non-secret breakdown of why [RequestViewLimit.admits] rejected a materialized request view. */
data class RequestMemoryRejection(
    val kind: Kind,
    val messageCount: Int,
    val maxMessages: Int,
    val imageCount: Int,
    val imageRawBytes: Long,
    val imagePeakBytes: Long,
    val maxImagePeakBytes: Long,
    val totalChars: Long,
    val replayChars: Long,
    val toolResultChars: Long,
    val maxChars: Long,
) {
    enum class Kind { MESSAGES, IMAGES, CHARS }

    fun summary(): String = when (kind) {
        Kind.MESSAGES -> "Messages: $messageCount > $maxMessages limit"
        Kind.IMAGES -> "Images: $imageCount (${formatByteSize(imageRawBytes)} raw, ${formatByteSize(imagePeakBytes)} peak > ${formatByteSize(maxImagePeakBytes)} limit)"
        Kind.CHARS -> buildString {
            append("Request size: ${formatCharSize(totalChars)} > ${formatCharSize(maxChars)} limit")
            val breakdown = buildList {
                if (replayChars > 0L) add("reasoning replay ${formatCharSize(replayChars)}")
                if (toolResultChars > 0L) add("tool output ${formatCharSize(toolResultChars)}")
            }
            if (breakdown.isNotEmpty()) append(" (${breakdown.joinToString(", ")})")
        }
    }
}

private fun formatByteSize(bytes: Long): String {
    val clamped = bytes.coerceAtLeast(0L)
    return when {
        clamped >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", clamped / (1024.0 * 1024.0))
        clamped >= 1024L -> String.format(Locale.ROOT, "%.0f KB", clamped / 1024.0)
        else -> "$clamped B"
    }
}

private fun formatCharSize(chars: Long): String {
    val clamped = chars.coerceAtLeast(0L)
    return when {
        clamped >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1fM chars", clamped / (1024.0 * 1024.0))
        clamped >= 1024L -> String.format(Locale.ROOT, "%.0fK chars", clamped / 1024.0)
        else -> "$clamped chars"
    }
}

data class RequestViewLimit(val maxMessages: Int = 4096, val maxChars: Long = 2L * 1024 * 1024) {
    init { require(maxMessages > 0 && maxChars > 0) }
    internal fun admits(messages: List<Message>): Boolean {
        if (messages.size > maxMessages || !ImagePayloadBudget.admitsMessages(messages)) return false
        var remaining = maxChars
        for (m in messages) {
            // Charge structure as well as strings (including opaque replay and tool bindings).
            remaining -= 64
            for (p in m.parts) {
                remaining -= 64 + (p.replay?.let { it.protocol.length.toLong() + it.model.length + it.payload.length } ?: 0)
                remaining -= when (p) {
                    is ContentPart.Text -> p.text.length.toLong()
                    is ContentPart.Media -> p.blob.id.length.toLong() + p.blob.mimeType.length
                    is ContentPart.Opaque -> 0L
                    is ContentPart.Reasoning -> (p.summary?.length ?: 0).toLong()
                    is ContentPart.ToolResult -> p.callId.length.toLong() + p.content.sumOf { child ->
                        64L + when (child) {
                            is ContentPart.Text -> child.text.length.toLong()
                            is ContentPart.Media -> child.blob.id.length.toLong() + child.blob.mimeType.length
                            else -> throw IllegalArgumentException("Invalid tool result content")
                        }
                    }
                    is ContentPart.ToolCall -> with(p.binding) { p.name.length.toLong() + p.argsJson.length +
                        provider.length + requestId.length + (responseId?.length ?: 0) + (wireId?.length ?: 0) + callId.length }
                }
                if (remaining < 0) return false
            }
        }
        return remaining >= 0
    }

    fun diagnose(messages: List<Message>): RequestMemoryRejection? {
        val imageUsage = ImagePayloadBudget.measureMessages(messages)
        var totalChars = 0L
        var replayChars = 0L
        var toolResultChars = 0L
        for (m in messages) {
            totalChars += 64L
            for (p in m.parts) {
                val rChars = p.replay?.let { it.protocol.length.toLong() + it.model.length + it.payload.length } ?: 0L
                replayChars += rChars
                val pChars = when (p) {
                    is ContentPart.Text -> p.text.length.toLong()
                    is ContentPart.Media -> p.blob.id.length.toLong() + p.blob.mimeType.length
                    is ContentPart.Opaque -> 0L
                    is ContentPart.Reasoning -> (p.summary?.length ?: 0).toLong()
                    is ContentPart.ToolResult -> {
                        val tr = p.callId.length.toLong() + p.content.sumOf { child ->
                            64L + when (child) {
                                is ContentPart.Text -> child.text.length.toLong()
                                is ContentPart.Media -> child.blob.id.length.toLong() + child.blob.mimeType.length
                                else -> 0L
                            }
                        }
                        toolResultChars += tr
                        tr
                    }
                    is ContentPart.ToolCall -> with(p.binding) { p.name.length.toLong() + p.argsJson.length +
                        provider.length + requestId.length + (responseId?.length ?: 0) + (wireId?.length ?: 0) + callId.length }
                }
                totalChars += 64L + rChars + pChars
            }
        }
        val kind = when {
            messages.size > maxMessages -> RequestMemoryRejection.Kind.MESSAGES
            !imageUsage.admits -> RequestMemoryRejection.Kind.IMAGES
            totalChars > maxChars -> RequestMemoryRejection.Kind.CHARS
            else -> return null
        }
        return RequestMemoryRejection(
            kind = kind,
            messageCount = messages.size,
            maxMessages = maxMessages,
            imageCount = imageUsage.count,
            imageRawBytes = imageUsage.rawBytes,
            imagePeakBytes = imageUsage.peakBytes,
            maxImagePeakBytes = ImagePayloadBudget.MAX_PEAK_BYTES,
            totalChars = totalChars,
            replayChars = replayChars,
            toolResultChars = toolResultChars,
            maxChars = maxChars,
        )
    }
}

/**
 * Request-view-only memory trim: never mutates durable SQLite history, never truncates text or
 * tool outputs, and never breaks (ToolCall, ToolResult) pairings.
 * 1. If total media exceeds [ImagePayloadBudget], keeps as many newest images as fit and replaces
 *    older images with compact text placeholders (same model as ToolResultMedia windowing).
 * 2. If total chars still exceed [limit], drops opaque reasoning/replay metadata from earlier turns
 *    first, then from earlier assistant steps if needed.
 */
internal fun trimMessagesForMemoryBudget(messages: List<Message>, limit: RequestViewLimit): List<Message>? {
    if (limit.admits(messages)) return messages
    var current = messages
    var changed = false

    // Pass 1: evict oldest images until ImagePayloadBudget admits the view.
    if (!ImagePayloadBudget.admitsMessages(current)) {
        val keptKeys = HashSet<Triple<Int, Int, Int>>()
        var remainingPeak = ImagePayloadBudget.MAX_PEAK_BYTES
        for (msgIdx in current.lastIndex downTo 0) {
            val m = current[msgIdx]
            for (partIdx in m.parts.lastIndex downTo 0) {
                when (val part = m.parts[partIdx]) {
                    is ContentPart.Media -> {
                        val peak = ImagePayloadBudget.peakBytesFor(part.blob.sizeBytes)
                        if (peak != null && peak <= remainingPeak) {
                            keptKeys += Triple(msgIdx, partIdx, -1)
                            remainingPeak -= peak
                        }
                    }
                    is ContentPart.ToolResult -> {
                        for (childIdx in part.content.lastIndex downTo 0) {
                            val child = part.content[childIdx] as? ContentPart.Media ?: continue
                            val peak = ImagePayloadBudget.peakBytesFor(child.blob.sizeBytes)
                            if (peak != null && peak <= remainingPeak) {
                                keptKeys += Triple(msgIdx, partIdx, childIdx)
                                remainingPeak -= peak
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
        current = current.mapIndexed { msgIdx, m ->
            var msgChanged = false
            val nextParts = m.parts.mapIndexed { partIdx, part ->
                when (part) {
                    is ContentPart.Media -> {
                        if (Triple(msgIdx, partIdx, -1) in keptKeys) part
                        else {
                            msgChanged = true
                            changed = true
                            textPart("[User image omitted to stay within device memory budget: ${part.blob.mimeType}; blob ${part.blob.id}]")
                        }
                    }
                    is ContentPart.ToolResult -> {
                        var trChanged = false
                        val nextContent = part.content.mapIndexed { childIdx, child ->
                            if (child is ContentPart.Media && Triple(msgIdx, partIdx, childIdx) !in keptKeys) {
                                trChanged = true
                                msgChanged = true
                                changed = true
                                textPart("[Tool media omitted to stay within device memory budget: ${child.blob.mimeType}; blob ${child.blob.id}]")
                            } else child
                        }
                        if (trChanged) toolResultPart(part.callId, nextContent, part.isError) else part
                    }
                    else -> part
                }
            }
            if (msgChanged) message(m.role, *nextParts.toTypedArray(), cacheBreakpoint = m.cacheBreakpoint) else m
        }
    }

    if (limit.admits(current)) return if (changed) current else null

    // Pass 2: strip stale Reasoning / replay payloads from older turns first, then all turns if still over char cap.
    val lastUserIdx = current.indexOfLast { it.role == Role.USER }
    if (lastUserIdx > 0) {
        val strippedPrior = stripReasoningReplayUpTo(current, exclusiveEnd = lastUserIdx)
        if (strippedPrior != null) {
            current = strippedPrior
            changed = true
        }
    }
    if (!limit.admits(current)) {
        val strippedAll = stripReasoningReplayUpTo(current, exclusiveEnd = current.size)
        if (strippedAll != null) {
            current = strippedAll
            changed = true
        }
    }

    return if (changed && limit.admits(current)) current else null
}

private fun stripReasoningReplayUpTo(messages: List<Message>, exclusiveEnd: Int): List<Message>? {
    var changed = false
    val result = buildList {
        messages.forEachIndexed { idx, msg ->
            if (idx >= exclusiveEnd) {
                add(msg)
                return@forEachIndexed
            }
            var msgChanged = false
            val nextParts = msg.parts.mapNotNull { part ->
                when {
                    part is ContentPart.Reasoning -> {
                        msgChanged = true
                        changed = true
                        null
                    }
                    part.replay != null -> {
                        msgChanged = true
                        changed = true
                        when (part) {
                            is ContentPart.Text -> textPart(part.text)
                            is ContentPart.ToolCall -> toolCallPart(part.binding, part.name, part.argsJson)
                            is ContentPart.Media -> mediaPart(part.kind, part.blob)
                            else -> part
                        }
                    }
                    else -> part
                }
            }
            if (!msgChanged) {
                add(msg)
            } else if (nextParts.isNotEmpty()) {
                add(message(msg.role, *nextParts.toTypedArray(), cacheBreakpoint = msg.cacheBreakpoint))
            } else {
                // Keep a tiny text placeholder so message roles/alternation remain strictly valid.
                val summaryText = msg.parts.filterIsInstance<ContentPart.Reasoning>()
                    .mapNotNull { it.summary?.takeIf { s -> s.isNotBlank() } }
                    .joinToString("\n")
                    .take(512)
                    .ifBlank { "[Reasoning omitted to fit memory budget]" }
                add(message(msg.role, textPart(summaryText), cacheBreakpoint = msg.cacheBreakpoint))
            }
        }
    }
    return if (changed) result else null
}
