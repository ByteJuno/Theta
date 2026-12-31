package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Message
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.workspace.WorkspaceBrowser
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import io.github.bytejuno.thetacore.memory.BriefStore
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*

internal data class ReferenceToken(
    val start: Int,
    val query: String,
    val end: Int = start + 1 + query.length,
    val quoted: Boolean = false,
)

internal data class ReferenceSelection(val expected: String, val token: ReferenceToken) {
    fun removeFrom(text: String): String? {
        if (text != expected || referenceToken(text, token.end) != token) return null
        return text.removeRange(token.start, token.end)
    }
}

private const val MAX_REFERENCE_QUERY = 128

/** Only the range left of a collapsed caret belongs to the active suggestion. */
internal fun referenceToken(input: String, cursor: Int = input.length, selectionEnd: Int = cursor): ReferenceToken? {
    if (cursor != selectionEnd || cursor !in 1..input.length) return null
    if (cursor < input.length && input[cursor].isLowSurrogate() && input[cursor - 1].isHighSurrogate()) return null
    val floor = (cursor - MAX_REFERENCE_QUERY - 1).coerceAtLeast(0)

    // An unfinished quoted path may contain spaces. A quote or line break in
    // earlier prose ends this scan, but a plain mention can still follow it.
    for (i in cursor - 1 downTo floor) {
        val ch = input[i]
        if (ch.isISOControl()) break
        if (ch != '"') continue
        if (i > 0 && isReferenceTrigger(input[i - 1]) && validReferenceBoundary(input, i - 1)) {
            return ReferenceToken(i - 1, input.substring(i + 1, cursor), cursor, quoted = true)
        }
        break
    }
    for (i in cursor - 1 downTo floor) {
        val ch = input[i]
        if (ch.isWhitespace() || ch.isISOControl() || ch in REFERENCE_BOUNDARY_PUNCTUATION) return null
        if (isReferenceTrigger(ch)) {
            if (!validReferenceBoundary(input, i)) return null
            return ReferenceToken(i, input.substring(i + 1, cursor))
        }
    }
    return null
}

private val REFERENCE_BOUNDARY_PUNCTUATION = setOf(
    '(', '[', '{', '<', '\u0060', ',', ';', '!', '?', '\'', '"',
    '，', '。', '、', '；', '：', '！', '？', '（', '）',
    '【', '】', '《', '》', '「', '」', '『', '』', '“', '”', '‘', '’',
)

private fun isReferenceTrigger(ch: Char): Boolean = ch == '@' || ch == '＠'

private fun validReferenceBoundary(input: String, index: Int): Boolean {
    if (index == 0) return true
    val before = input[index - 1]
    return before.isWhitespace() || before in REFERENCE_BOUNDARY_PUNCTUATION
}

// Check the typed prefix before resolving it. WorkspaceBrowser also verifies each directory
// component and excludes symbolic links both when listing and opening the selected file.
internal fun validReferencePath(query: String): Boolean {
    val drive = query.firstOrNull()?.isLetter() == true && query.getOrNull(1) == ':'
    if (drive || query.startsWith('/') || '\\' in query || "//" in query) return false
    return query.split('/').none { it == "." || it == ".." }
}

internal data class ReferenceBreadcrumb(val name: String, val path: String)

internal fun referenceBreadcrumbs(path: String): List<ReferenceBreadcrumb> {
    if (path.isEmpty()) return emptyList()
    var end = -1
    return path.split('/').map { name ->
        end += 1 + name.length
        ReferenceBreadcrumb(name, path.take(end))
    }
}

internal enum class ReferenceKind(val title: Int) {
    FILE(R.string.ref_files), CHAT(R.string.ref_chats), MEMORY(R.string.ref_memory), BRIEF(R.string.ref_briefs), MCP(R.string.ref_mcp)
}

internal data class ReferenceExcerpt(val text: String, val earlier: Boolean = false,
    val clipped: Boolean = false, val uncheckedTail: Boolean = false)

internal class ReferenceChoice(val label: String, val folder: String? = null,
    private val transcript: (suspend () -> ReferenceExcerpt)? = null,
    private val loadText: suspend () -> String = { "" }) {
    suspend fun preview() = transcript?.invoke() ?: ReferenceExcerpt(loadText())
    suspend fun load() = preview().text
}

internal fun referenceTranscript(messages: List<Message>): String = transcriptExcerpt(messages).text

internal fun transcriptExcerpt(messages: List<Message>, earlierPage: Boolean = false): ReferenceExcerpt {
    val lines = ArrayDeque<ReferenceExcerpt>()
    var earlier = earlierPage
    for (message in messages.asReversed()) {
        if (message.role == Role.TOOL || message.taskEventId != null) continue
        if (lines.size == 10) {
            if (earlier || message.parts.any { it is ContentPart.Text && it.text.isNotBlank() }) {
                earlier = true
                break
            }
        } else referenceMessage(message)?.let { lines.addFirst(it) }
    }
    return ReferenceExcerpt(lines.joinToString("\n\n") { it.text }, earlier,
        lines.any { it.clipped }, lines.any { it.uncheckedTail })
}

private fun referenceMessage(message: Message): ReferenceExcerpt? {
    val line = StringBuilder(message.role.name).append('\n')
    val bodyStart = line.length
    val limit = bodyStart + 4000
    var end = bodyStart
    var clipped = false
    var unchecked = false
    for ((index, part) in message.parts.withIndex()) {
        if (part !is ContentPart.Text) continue
        val text = documentExportText(part.text)
        val start = if (line.length == bodyStart) text.indexOfFirst { !it.isWhitespace() } else 0
        if (start < 0) continue
        if (line.length > bodyStart && line.length < limit) line.append('\n')
        val count = minOf(text.length - start, limit - line.length)
        // Trim the joined message before clipping. A nonblank past the limit makes
        // whitespace already in the prefix internal, including part separators.
        val last = text.indexOfLast { !it.isWhitespace() }
        if (last >= start) end = line.length + minOf(count, last - start + 1)
        line.append(text, start, start + count)
        if (end == limit) {
            clipped = last >= start + count
            // Do not read any later body just to classify an exact fit.
            unchecked = !clipped && (index + 1 until message.parts.size).any { message.parts[it] is ContentPart.Text }
            break
        }
    }
    if (end == bodyStart) return null
    val text = line.substring(0, end).trimEnd { it.isHighSurrogate() }
    return ReferenceExcerpt(text, clipped = clipped || text.length < end, uncheckedTail = unchecked)
}

// Do not smuggle removed text (e.g. the first line of a memory) into the attachment metadata.
internal fun referenceCaption(kind: ReferenceKind, title: String, fileLabel: () -> String): String =
    if (kind == ReferenceKind.FILE) fileLabel() else title

internal const val REFERENCE_TEXT_LIMIT = 64_000

internal fun canAttachReference(text: String): Boolean =
    text.length <= REFERENCE_TEXT_LIMIT && text.isNotBlank()

internal fun referenceDocument(label: String, text: String): ComposerDocument {
    require(canAttachReference(text))
    val safe = label.filterNot { it.isISOControl() || it in "/\\" }.trim().take(145).trimEnd { it.isHighSurrogate() }
    return ComposerDocument(UUID.randomUUID().toString(), "@$safe.txt", "text/plain", text.toByteArray().size.toLong(), text)
}

internal suspend fun WorkspaceBrowser.fileReferences(folder: String, query: String): List<ReferenceChoice> =
    entries(folder).filter { it.folder || it.name.contains(query, true) }
        .sortedBy { !it.name.contains(query, true) }.map { entry ->
            if (entry.folder) ReferenceChoice(entry.name + "/", entry.path)
            else ReferenceChoice(entry.path) {
                val file = preview(entry.path, 48_000)
                val content = requireNotNull(file.text)
                if (file.truncated) content + "\n[…]" else content
            }
        }

internal suspend fun BriefStore.references(query: String): List<ReferenceChoice> {
    val book = read()
    val research = book.research.filter { it.matches(query) }.map { note ->
        ReferenceChoice(note.title + " · " + note.slug) {
            check(note in read().research)
            note.markdown()
        }
    }
    return research + book.visible().filter { it.reference().contains(query, ignoreCase = true) }.map { note ->
        val label = listOf(note.topic, java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(note.time)))
            .filter { it.isNotBlank() }.joinToString(" · ")
        ReferenceChoice(label) {
            check(note in read().visible())
            note.reference()
        }
    }
}

// Keep lookup identity independent of streaming, project renames and draft edits.
internal data class ReferenceOwner(val session: String, val groupId: String?, val createdAt: Long?,
    val directory: String?, val characterId: String?)

internal fun ChatState.referenceOwner(recoveryMode: Boolean): ReferenceOwner? {
    val session = sessionId ?: return null
    if (recoveryMode || archivedTask != null) return null
    return ReferenceOwner(session, currentGroup?.id, currentGroup?.createdAt, currentGroup?.workingDirectory,
        character?.characterId)
}

internal interface ReferenceLookup {
    val kinds: List<ReferenceKind>
    suspend fun search(kind: ReferenceKind, query: String, folder: String): List<ReferenceChoice>
}

internal class ReferenceSource(private val host: ThetaApplication, private val current: String,
    private val project: String?, private val story: Boolean) : ReferenceLookup {
    override val kinds = ReferenceKind.entries.filter { !story || it == ReferenceKind.FILE || it == ReferenceKind.MCP }

    override suspend fun search(kind: ReferenceKind, query: String, folder: String): List<ReferenceChoice> {
        require(kind in kinds)
        return when (kind) {
            ReferenceKind.FILE -> {
                val root = project?.takeIf { it.isNotBlank() }?.let(::File)
                val browser = WorkspaceBrowser(root ?: WorkspaceManager.get(host).rootDir, root != null)
                browser.fileReferences(folder, query)
            }
            ReferenceKind.CHAT -> {
                val metadata = requireNotNull(host.hostTools().sessionStore).sessionMetadata
                metadata.page(query = query, limit = 50).sessions
                    .filter { it.sessionId != current }.map { chat ->
                        val title = chat.customTitle ?: chat.text?.take(80) ?: chat.sessionId
                        ReferenceChoice(title, transcript = {
                            val ctx = currentCoroutineContext()
                            val slice = requireNotNull(metadata.readTranscript(chat.sessionId, 40,
                                checkCancelled = { ctx.ensureActive() }))
                            transcriptExcerpt(slice.messages, earlierPage = slice.startIndex > 0)
                        })
                    }
            }
            ReferenceKind.MEMORY -> {
                val store = requireNotNull(host.hostTools().sessionStore).memories
                if (!store.enabled()) return emptyList()
                store.search(query, limit = 50, requireEnabled = true).map { memory ->
                    ReferenceChoice(memory.category + " · " + memory.content.take(60)) {
                        check(store.enabled() && store.get(memory.id) == memory)
                        memory.content
                    }
                }
            }
            ReferenceKind.BRIEF -> host.briefings.references(query)
            ReferenceKind.MCP -> host.mcp.connections.value
                .filter { it.enabled && it.name.contains(query, true) }.map { server ->
                    // No endpoints, headers, tokens, or implicit tool invocation.
                    ReferenceChoice(server.name) { "MCP server: " + server.name + "\nID: " + server.id }
                }
        }
    }
}
