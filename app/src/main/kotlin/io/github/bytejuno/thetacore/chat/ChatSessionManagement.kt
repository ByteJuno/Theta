package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.Writer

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
) {
    private var query = ""
    private var cursor: String? = null
    private fun idle() { check(!state.value.active && !state.value.pending && !state.value.loading) }
    fun search(value: String) = operation {
        require(value.length <= 512)
        query = value
        reload()
    }
    fun more() = operation {
        if (!state.value.moreSessionsAvailable) return@operation
        val page = store().sessionMetadata.page(cursor, query)
        cursor = page.cursor
        state.update { it.copy(sessions = visible((it.sessions + page.sessions).distinctBy { s -> s.sessionId }), moreSessionsAvailable = page.hasMore) }
    }
    private fun visible(page: List<SessionPreview>): List<SessionPreview> {
        // Retain the selected-row affordance in an unfiltered drawer; search never injects non-hits.
        val selected = state.value.sessionId?.takeIf { query.isBlank() }?.let { store().sessionPreview(it) }
        return (listOfNotNull(selected) + page).distinctBy { it.sessionId }.sortedByDescending { it.pinned }
    }
    /** Called inside the owner's operation gate after any selection/deletion, sharing query and cursor. */
    fun reload() {
        val page = store().sessionMetadata.page(query = query)
        cursor = page.cursor
        state.update { it.copy(sessions = visible(page.sessions), moreSessionsAvailable = page.hasMore) }
    }
    fun rename(id: String, title: String?) = operation { idle(); store().sessionMetadata.rename(id,title); reload() }
    fun pin(id: String, pinned: Boolean) = operation { idle(); store().sessionMetadata.pin(id,pinned); reload() }
    fun export(id: String, redactor: () -> ExportRedactor, output: () -> Writer, cleanup: () -> Unit) = operation {
        var ownsLoading = false
        try {
            idle()
            ownsLoading = true
            state.update { it.copy(loading = true, error = null, notice = null) }
            val safe = redactor() // Credentials must be readable before creating any output.
            val title = store().sessionPreview(id).customTitle
            val borrowed = current()?.takeIf { it.sessionId == id }
            val history = borrowed ?: store().openHistory(id)
            try {
                val context = currentCoroutineContext()
                output().use { exportSessionMarkdown(history, title, it, safe,
                    checkCancelled = { context.ensureActive() }, toolStatus = toolStatus, exportText = ::documentExportText) }
            } finally { if (borrowed == null) history.close() }
            state.update { it.copy(notice = R.string.session_export_saved) }
        } catch (error: Exception) {
            runCatching(cleanup)
            if (error is CancellationException) throw error
            state.update { it.copy(error = R.string.session_export_failed) }
        } finally { if (ownsLoading) state.update { it.copy(loading = false) } }
    }
}
