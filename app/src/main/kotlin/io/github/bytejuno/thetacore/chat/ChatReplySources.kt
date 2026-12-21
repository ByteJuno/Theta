package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.chat.markdown.*
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal enum class ReplySourceKind { ANSWER, FETCH, SEARCH }
internal data class ReplySource(val url: String, val title: String, val host: String,
    val kinds: Set<ReplySourceKind>, val excerpt: String = String())

private const val SOURCE_LIMIT = 100
private val whitespace = Regex("\\s+")
private val directionalControls = Regex("[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]")
private fun String.cleanLabel(limit: Int) = take(limit).replace(directionalControls, String()).replace(whitespace, " ").trim()

/** Preserve query strings and section fragments. Never dereference links to produce previews. */
private fun source(url: String, title: String, kind: ReplySourceKind, excerpt: String = String()): ReplySource? {
    if (url.length > 8192 || safeMarkdownUrl(url) == null || directionalControls.containsMatchIn(url)) return null
    val uri = URI(url)
    if (uri.port > 65535 || uri.port == 0) return null
    val host = uri.host.lowercase()
    return ReplySource(url, title.cleanLabel(256).ifEmpty { host }, host, setOf(kind), excerpt.cleanLabel(240))
}

internal fun MarkdownDocument.replyLinks(): List<ReplySource> {
    val links = linkedMapOf<String, ReplySource>()
    fun read(runs: List<MarkdownRun>) {
        var i = 0
        while (i < runs.size && links.size < SOURCE_LIMIT) {
            val run = runs[i++]
            val url = run.style.link ?: continue
            val label = StringBuilder(run.text.take(256))
            while (i < runs.size && runs[i].style.link == url) {
                if (label.length < 256) label.append(runs[i].text.take(256 - label.length))
                i++
            }
            if (url !in links) source(url, label.toString(), ReplySourceKind.ANSWER)?.let { links[url] = it }
        }
    }
    fun visit(block: MarkdownBlock) {
        if (links.size >= SOURCE_LIMIT) return
        when (block) {
            is MarkdownBlock.Paragraph -> read(block.runs)
            is MarkdownBlock.ListEntry -> block.blocks.forEach(::visit)
            is MarkdownBlock.Quote -> block.blocks.forEach(::visit)
            is MarkdownBlock.Table -> {
                block.headers.forEach { read(it.runs) }
                block.rows.forEach { row -> row.forEach { read(it.runs) } }
            }
            is MarkdownBlock.Code, is MarkdownBlock.Math, MarkdownBlock.Rule -> Unit
        }
    }
    blocks.forEach(::visit)
    return links.values.toList()
}

internal fun InvocationRecord.webSourceKind(session: String): ReplySourceKind? {
    if (input.sessionId != session || state != Status.SUCCEEDED || result?.inconsistentRead != false ||
        recoveryPending || restartRequired || result?.output?.warning != null) return null
    return when (input.definition?.builtinToolKey) {
        "host/web_fetch" -> ReplySourceKind.FETCH
        "host/web_search" -> ReplySourceKind.SEARCH
        else -> null
    }
}

/** Bind tool results by their internal call ID to a completed answer on the same history page.
 * The first visible message may follow a page boundary. Do not assume its missing user turn. */
internal fun webRecordsForAnswer(state: ChatState, index: Int): List<InvocationRecord> {
    val session = state.sessionId ?: return emptyList()
    val answer = state.messages.getOrNull(index) ?: return emptyList()
    if (answer.role != Role.ASSISTANT || answer.parts.any { it is ContentPart.ToolCall } ||
        answer.parts.none { it is ContentPart.Text && it.text.isNotBlank() }) return emptyList()
    val found = linkedMapOf<String, InvocationRecord>()
    for (position in index - 1 downTo 0) {
        val message = state.messages[position]
        if (message.role == Role.USER) break
        if (message.role != Role.ASSISTANT) continue
        if (message.parts.none { it is ContentPart.ToolCall } && message.parts.any { it is ContentPart.Text && it.text.isNotBlank() }) break
        for (part in message.parts.asReversed()) {
            val id = (part as? ContentPart.ToolCall)?.binding?.callId ?: continue
            val record = state.records[id] ?: continue
            if (record.callId == id && record.webSourceKind(session) != null) found[id] = record
            if (found.size >= 32) return found.values.toList().asReversed()
        }
    }
    return found.values.toList().asReversed()
}

// A fetch puts the final URL and title before the page body. Even if the archived body
// is too large to load, the normalized prefix still contains both complete fields.
private fun fetchMetadata(json: String): JsonObject? {
    if (!json.startsWith("{\"url\":")) return null
    val end = json.indexOf(",\"text\":")
    if (end !in 1..20_000) return null
    return try { Json.parseToJsonElement(json.substring(0, end) + "}") as? JsonObject }
    catch (_: IllegalArgumentException) { null }
}

private fun JsonObject.field(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

internal suspend fun webReplySources(session: String, records: List<InvocationRecord>,
    archived: (suspend (String, String) -> JsonObject?)?): List<ReplySource> {
    val result = mutableListOf<ReplySource>()
    for (record in records.take(32)) {
        val kind = record.webSourceKind(session) ?: continue
        val text = record.result?.text ?: continue
        val json = text.removePrefix("[structured JSON]\n")
        val payload = try {
            when {
                kind == ReplySourceKind.FETCH && json.contains("[Truncated tool result;") -> fetchMetadata(json)
                json.startsWith('{') && json.endsWith('}') -> Json.parseToJsonElement(json) as? JsonObject
                else -> null
            }
        } catch (_: IllegalArgumentException) { null } ?: try {
            if (record.result?.output == null) null else archived?.invoke(session, record.callId)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null } ?: continue
        if (kind == ReplySourceKind.FETCH) {
            source(payload.field("url"), payload.field("title"), kind)?.let(result::add)
        } else {
            val candidates = payload["results"] as? JsonArray ?: continue
            for (value in candidates.take(10)) {
                val row = value as? JsonObject ?: continue
                source(row.field("url"), row.field("title"), kind, row.field("snippet"))?.let(result::add)
            }
        }
    }
    return result.sortedBy { if (ReplySourceKind.FETCH in it.kinds) 0 else 1 }
}

internal fun mergeReplySources(links: List<ReplySource>, web: List<ReplySource>): List<ReplySource> {
    val result = linkedMapOf<URI, ReplySource>()
    for (item in links + web) {
        val key = URI(item.url)
        val previous = result[key]
        if (previous == null) {
            if (result.size < SOURCE_LIMIT) result[key] = item
        } else {
            val useNewTitle = previous.title == previous.host || previous.title == previous.url
            result[key] = previous.copy(kinds = previous.kinds + item.kinds,
                title = if (useNewTitle) item.title else previous.title,
                excerpt = previous.excerpt.ifBlank { item.excerpt })
        }
    }
    return result.values.toList()
}

internal fun filterReplySources(items: List<ReplySource>, kind: ReplySourceKind?, query: String): List<ReplySource> {
    val words = query.trim().split(whitespace).filter(String::isNotEmpty)
    return items.filter { item -> (kind == null || kind in item.kinds) && words.all { term ->
        item.url.contains(term, true) || item.title.contains(term, true) || item.excerpt.contains(term, true)
    } }
}

internal fun replySourceAddresses(items: List<ReplySource>) = items.joinToString("\n") { it.url }
