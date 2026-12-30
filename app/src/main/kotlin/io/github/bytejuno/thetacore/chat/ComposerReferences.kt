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

internal data class ReferenceToken(val start: Int, val query: String)

internal fun referenceToken(input: String): ReferenceToken? {
    val at = input.lastIndexOf('@')
    if (at < 0 || input.length - at > 129) return null
    val before = input.getOrNull(at - 1)
    if (before != null && (before.isDigit() || before in 'a'..'z' || before in 'A'..'Z' ||
            before in "@._+-/")) return null
    val query = input.substring(at + 1)
    if (query.any { it.isWhitespace() || it.isISOControl() }) return null
    return ReferenceToken(at, query)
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

internal fun referenceDocument(label: String, text: String): ComposerDocument {
    require(text.isNotBlank() && text.length <= 64_000)
    val safe = label.filterNot { it.isISOControl() || it in "/\\" }.trim().take(145).trimEnd { it.isHighSurrogate() }
    return ComposerDocument(UUID.randomUUID().toString(), "@$safe.txt", "text/plain", text.toByteArray().size.toLong(), text)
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
                browser.entries(folder).filter { it.folder || it.name.contains(query, true) }
                    .sortedBy { !it.name.contains(query, true) }.map { entry ->
                        if (entry.folder) ReferenceChoice(entry.name + "/", entry.path)
                        else ReferenceChoice(entry.path) {
                            val preview = browser.preview(entry.path, 48_000)
                            val content = requireNotNull(preview.text)
                            if (preview.truncated) content + "\n[…]" else content
                        }
                    }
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
