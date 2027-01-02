package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.SessionGroupFilter
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.Writer
import java.util.concurrent.atomic.AtomicLong

internal const val SESSION_MARKDOWN_MIME = "text/markdown"
internal const val SESSION_EXPORT_WRITE_MODE = "wt"
internal fun sessionExportFilename() = "Theta-${java.time.LocalDate.now()}.md"

/** Uses the owner's existing operation gate; export and metadata updates cannot race a run. */
internal class ChatSessionManagement(
    private val state: MutableStateFlow<ChatState>,
    private val operation: (suspend () -> Unit) -> Job,
    private val store: () -> AndroidAgentStore,
    private val current: () -> SqliteRunHistory?,
    private val toolStatus: (String) -> String? = { null },
    private val isSessionBusy: (String) -> Boolean = { id ->
        val s = state.value
        id in s.activeSessionIds || (id == s.sessionId && (s.active || s.pending))
    },
    private val onManualRename: (String) -> Unit = {},
    private val onGroupDeleted: suspend (String) -> Unit = {},
) {
    private var query = ""
    private var selectedGroup: SessionGroupFilter = SessionGroupFilter.All
    private val searchSequence = AtomicLong()
    private var cursor: String? = null
    private fun ready() { check(!state.value.loading) }
    fun search(value: String): Job {
        val request = searchSequence.incrementAndGet()
        return operation {
            if (request != searchSequence.get()) return@operation
            require(value.length <= 512)
            query = value
            reload()
        }
    }
    fun more() = operation {
        if (!state.value.moreSessionsAvailable) return@operation
        val page = store().sessionMetadata.page(cursor, query, groupFilter = selectedGroup)
        cursor = page.cursor
        state.update { it.copy(sessions = visible((it.sessions + page.sessions).distinctBy { s -> s.sessionId }), moreSessionsAvailable = page.hasMore) }
    }
    private fun visible(page: List<SessionPreview>): List<SessionPreview> {
        // Retain the selected-row affordance for visible chats; never inject unpromoted task archives.
        val metadata = store().sessionMetadata
        val selected = state.value.sessionId?.takeIf {
            query.isBlank() && selectedGroup == SessionGroupFilter.All && metadata.isVisibleChat(it)
        }?.let { id -> page.firstOrNull { it.sessionId == id } ?: store().sessionPreview(id) }
        // A monitor can outlive the first page. Resolve only missing, visible chats
        // when the drawer reloads, keeping the original page cursor and search scope.
        val running = if (query.isBlank()) state.value.runningSessionIds else emptySet()
        val extra = if (running.isEmpty()) emptyList() else running.asSequence()
            .filter { id -> id != selected?.sessionId && page.none { it.sessionId == id } }
            .mapNotNull(metadata::sessionPreviewIfVisible)
            .filter { row ->
                when (val scope = selectedGroup) {
                    SessionGroupFilter.All -> true
                    SessionGroupFilter.Ungrouped -> row.groupId == null
                    is SessionGroupFilter.Group -> row.groupId == scope.groupId
                }
            }
            .toList()
        return (listOfNotNull(selected) + page + extra).distinctBy { it.sessionId }.sortedByDescending { it.pinned }
    }
    fun reloadChannels() {
        val metadata = store().sessionMetadata
        val channels = metadata.taskArchives.channels()
        val archivedTask = state.value.sessionId?.let { metadata.taskArchives.forSession(it, unpromotedOnly = true) }
        state.update { it.copy(taskChannels = channels, archivedTask = archivedTask) }
    }

    /** Called inside the owner's operation gate after any selection/deletion, sharing query and cursor. */
    fun reload() {
        val metadata = store().sessionMetadata
        val groups = metadata.listGroups()
        val channels = metadata.taskArchives.channels()
        val currentGroup = state.value.sessionId?.let(metadata::groupForSession)
        val archivedTask = state.value.sessionId?.let { metadata.taskArchives.forSession(it, unpromotedOnly = true) }
        val group = selectedGroup as? SessionGroupFilter.Group
        if (groups.isEmpty() || (group != null && groups.none { it.id == group.groupId })) {
            selectedGroup = SessionGroupFilter.All
        }
        val page = metadata.page(query = query, groupFilter = selectedGroup)
        cursor = page.cursor
        val rows = visible(page.sessions)
        val selected = state.value.sessionId?.let { id ->
            rows.firstOrNull { it.sessionId == id } ?: metadata.sessionPreviewIfVisible(id)
        }
        state.update { it.copy(sessions = rows, selectedPreview = selected, moreSessionsAvailable = page.hasMore,
            groups = groups, currentGroup = currentGroup, selectedGroup = selectedGroup,
            taskChannels = channels, archivedTask = archivedTask) }
    }
    fun selectGroup(filter: SessionGroupFilter) = operation {
        ready()
        selectedGroup = filter
        reload()
    }

    fun createGroup(name: String, sessionIds: Set<String> = emptySet()) = operation {
        ready()
        store().sessionMetadata.createGroupForSessions(name, sessionIds)
        reload()
    }

    fun renameGroup(id: String, name: String) = operation {
        ready()
        store().sessionMetadata.renameGroup(id, name)
        reload()
    }

    fun deleteGroup(id: String) = operation {
        ready()
        store().sessionMetadata.deleteGroup(id)
        runCatching { onGroupDeleted(id) }
        reload()
    }

    fun assignSessionGroup(sessionIds: Set<String>, groupId: String?) = operation {
        ready()
        store().sessionMetadata.assignGroupToSessions(sessionIds, groupId)
        reload()
    }

    fun admitNewSession(history: SqliteRunHistory) {
        val group = selectedGroup as? SessionGroupFilter.Group ?: return
        ready()
        store().sessionMetadata.assignGroup(history.sessionId, group.groupId)
    }
    fun rename(id: String, title: String?) = operation {
        ready()
        store().sessionMetadata.rename(id, title)
        onManualRename(id)
        reload()
    }
    fun pin(id: String, pinned: Boolean) = operation { ready(); store().sessionMetadata.pin(id,pinned); reload() }
    fun refreshTitle(id: String) {
        if (query.isNotBlank()) return reload()
        val updated = store().sessionPreview(id)
        state.update { s -> s.copy(sessions = s.sessions.map { if (it.sessionId == id) updated else it },
            selectedPreview = if (s.sessionId == id) updated else s.selectedPreview) }
    }
    fun pinSessions(ids: Set<String>, pinned: Boolean) = operation {
        ready()
        store().sessionMetadata.pinSessions(ids, pinned)
        reload()
    }
    /** Supply deleteNewDocument only when the caller created and owns this particular document. */
    fun export(id: String, redactor: () -> ExportRedactor, output: () -> Writer,
               deleteNewDocument: (() -> Unit)? = null) = operation {
        var ownsLoading = false
        try {
            check(!state.value.loading && !isSessionBusy(id))
            ownsLoading = true
            state.update { it.copy(loading = true, error = null, notice = null) }
            val safe = redactor() // Credentials must be readable before creating any output.
            val title = store().sessionPreview(id).customTitle
            val borrowed = current()?.takeIf { it.sessionId == id }
            val history = borrowed ?: store().openHistory(id)
            try {
                val context = currentCoroutineContext()
                FirstWriteOpensDocument { context.ensureActive(); output() }.use { exportSessionMarkdown(history, title, it, safe,
                    checkCancelled = { context.ensureActive() }, toolStatus = toolStatus, exportText = ::documentExportText) }
            } finally { if (borrowed == null) history.close() }
            state.update { it.copy(notice = R.string.session_export_saved) }
        } catch (error: Exception) {
            deleteNewDocument?.let { runCatching(it) }
            if (error is CancellationException) throw error
            state.update { it.copy(error = R.string.session_export_failed) }
        } finally { if (ownsLoading) state.update { it.copy(loading = false) } }
    }
}

/** Opening a provider stream in truncate mode already modifies the selected document. */
private class FirstWriteOpensDocument(private val open: () -> Writer) : Writer() {
    private var destination: Writer? = null

    override fun write(buffer: CharArray, offset: Int, length: Int) {
        if (length == 0) return
        val writer = destination ?: open().also { destination = it }
        writer.write(buffer, offset, length)
    }

    override fun flush() { destination?.flush() }
    override fun close() { destination?.close() }
}
