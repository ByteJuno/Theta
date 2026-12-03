package io.github.bytejuno.thetacore.agent.protocol

/** Bounded one-level tool content; nested calls/results are never allowed. */
fun Message.mediaParts(): List<ContentPart.Media> = parts.flatMap { part -> when (part) {
    is ContentPart.Media -> listOf(part)
    is ContentPart.ToolResult -> part.content.filterIsInstance<ContentPart.Media>()
    else -> emptyList()
} }

/** Keep calls, result order and user messages intact; only unsupported tool media becomes text. */
fun toolMediaRequest(request: ChatRequest, supports: (MediaKind) -> Boolean): ChatRequest {
    return projectToolMedia(request) { item ->
        if (supports(item.kind)) null else "unavailable for this model"
    }
}

/** Maximum number of recent tool-result images retained in an outbound model request. */
const val DEFAULT_ACTIVE_TOOL_IMAGE_WINDOW = 2

/** Request-only degradation. Read one bounded attachment at a time, never retain image bytes
 * alongside the request or change durable history, user attachments, effects or call bindings.
 * Keeps only the most recent [maxActiveToolMedia] supported & available tool images so long
 * multi-step screen tasks do not exhaust the image payload budget or waste context tokens. */
fun availableToolMediaRequest(
    request: ChatRequest,
    reader: MediaContentReader?,
    checkAvailability: Boolean = true,
    maxActiveToolMedia: Int = DEFAULT_ACTIVE_TOOL_IMAGE_WINDOW,
    supports: (ContentPart.Media) -> Boolean,
): ChatRequest {
    require(maxActiveToolMedia >= 0) { "maxActiveToolMedia must be non-negative" }
    val activeKeys = HashSet<Triple<Int, Int, Int>>()
    if (maxActiveToolMedia > 0) {
        var remaining = maxActiveToolMedia
        outer@ for (msgIdx in request.messages.lastIndex downTo 0) {
            val m = request.messages[msgIdx]
            if (m.role != Role.TOOL) continue
            for (partIdx in m.parts.lastIndex downTo 0) {
                val part = m.parts[partIdx] as? ContentPart.ToolResult ?: continue
                for (itemIdx in part.content.lastIndex downTo 0) {
                    val item = part.content[itemIdx] as? ContentPart.Media ?: continue
                    if (!supports(item)) continue
                    if (checkAvailability && (reader == null || reader.unavailableReason(item.blob) != null)) continue
                    activeKeys += Triple(msgIdx, partIdx, itemIdx)
                    if (--remaining == 0) break@outer
                }
            }
        }
    }
    return projectToolMediaIndexed(request) { msgIdx, partIdx, itemIdx, item ->
        val key = Triple(msgIdx, partIdx, itemIdx)
        when {
            !supports(item) -> "unavailable for this model or media format"
            checkAvailability && reader == null -> "reader unavailable"
            checkAvailability -> reader?.unavailableReason(item.blob)
                ?: if (key in activeKeys) null
                else "omitted from active window (older observation)"
            key !in activeKeys -> "omitted from active window (older observation)"
            else -> null
        }
    }
}

private fun projectToolMedia(request: ChatRequest, unavailable: (ContentPart.Media) -> String?): ChatRequest =
    projectToolMediaIndexed(request) { _, _, _, item -> unavailable(item) }

private fun projectToolMediaIndexed(
    request: ChatRequest,
    unavailable: (msgIdx: Int, partIdx: Int, itemIdx: Int, item: ContentPart.Media) -> String?,
): ChatRequest {
    var changed = false
    val messages = request.messages.mapIndexed { msgIdx, m ->
        if (m.role != Role.TOOL) m else message(m.role, *m.parts.mapIndexed { partIdx, part ->
            if (part !is ContentPart.ToolResult) part
            else {
                var resultChanged = false
                val content = part.content.mapIndexed { itemIdx, item ->
                    val reason = (item as? ContentPart.Media)?.let { unavailable(msgIdx, partIdx, itemIdx, it) }
                    if (reason == null) item else {
                        changed = true
                        resultChanged = true
                        textPart("[Tool media $reason: ${item.kind}; ${item.blob.mimeType}; blob ${item.blob.id}]")
                    }
                }
                if (resultChanged) toolResultPart(part.callId, content, part.isError) else part
            }
        }.toTypedArray(), cacheBreakpoint = m.cacheBreakpoint)
    }
    return if (!changed) request else object : ChatRequest by request { override val messages = messages }
}
