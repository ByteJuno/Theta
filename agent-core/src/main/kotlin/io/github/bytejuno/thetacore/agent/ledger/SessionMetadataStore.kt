package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.SQLiteConnection
import io.github.bytejuno.thetacore.agent.run.HistoryCodec
import io.github.bytejuno.thetacore.agent.run.HistoryMatch
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.agent.run.SESSION_PREVIEW_BYTES
import io.github.bytejuno.thetacore.agent.run.SESSION_PREVIEW_KEY
import io.github.bytejuno.thetacore.agent.run.decodePreview
import io.github.bytejuno.thetacore.agent.run.previewText
import io.github.bytejuno.thetacore.agent.run.TranscriptSlice

const val SESSION_TITLE_LIMIT = 120

/** Kept separate from history revisions: renaming cannot invalidate a run or its ledger. */
internal fun createSessionMetadataSchema(db: SQLiteConnection) {
    // Some older migration fixtures already have later columns; never rebuild the table.
    val columns = db.prepare("PRAGMA table_info(sessions)").use { q ->
        buildSet { while (q.step()) add(q.getText(1)) }
    }
    if ("updated_at" !in columns) db.execute("ALTER TABLE sessions ADD COLUMN updated_at INTEGER")
    if ("custom_title" !in columns) db.execute("ALTER TABLE sessions ADD COLUMN custom_title TEXT CHECK(custom_title IS NULL OR length(custom_title)<=120)")
    if ("pinned" !in columns) db.execute("ALTER TABLE sessions ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0 CHECK(pinned IN (0,1))")
    db.execute("CREATE INDEX IF NOT EXISTS sessions_pinned_order ON sessions(pinned DESC,session_id DESC)")
    // Only the host can create this relation. Older SDK sessions may share a prefix with
    // delegated work and remain ordinary chats unless an explicit link was recorded.
    db.execute("""CREATE TABLE IF NOT EXISTS delegated_sessions (
        session_id TEXT PRIMARY KEY NOT NULL REFERENCES sessions(session_id) ON DELETE CASCADE,
        parent_id TEXT NOT NULL REFERENCES sessions(session_id) ON DELETE RESTRICT,
        CHECK(session_id <> parent_id)
    ) WITHOUT ROWID""")
    db.execute("CREATE INDEX IF NOT EXISTS delegated_parent ON delegated_sessions(parent_id)")
    createTaskArchiveSchema(db)
    db.execute("""CREATE TABLE IF NOT EXISTS chat_drafts (
        session_id TEXT PRIMARY KEY NOT NULL REFERENCES sessions(session_id) ON DELETE CASCADE,
        quick INTEGER NOT NULL CHECK(quick IN (0,1))
    ) WITHOUT ROWID""")
    // One durable composer outside the drawer. A committed first turn releases this slot.
    db.execute("""CREATE TABLE IF NOT EXISTS assistant_draft (
        slot INTEGER PRIMARY KEY CHECK(slot=1),
        session_id TEXT NOT NULL REFERENCES sessions(session_id) ON DELETE CASCADE
    )""")
    db.execute("""CREATE TABLE IF NOT EXISTS chat_selection (
        slot INTEGER PRIMARY KEY CHECK(slot=1),
        session_id TEXT NOT NULL REFERENCES sessions(session_id) ON DELETE CASCADE
    )""")
    db.execute("""CREATE TABLE IF NOT EXISTS session_groups (
        group_id TEXT PRIMARY KEY NOT NULL,
        name TEXT NOT NULL CHECK(length(name) BETWEEN 1 AND 48),
        sort_order INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL
    ) WITHOUT ROWID""")
    val groupColumns = db.prepare("PRAGMA table_info(session_groups)").use { q ->
        buildSet { while (q.step()) add(q.getText(1)) }
    }
    if ("instructions" !in groupColumns) db.execute("ALTER TABLE session_groups ADD COLUMN instructions TEXT NOT NULL DEFAULT '' CHECK(length(instructions) <= 4000)")
    if ("working_directory" !in groupColumns) db.execute("ALTER TABLE session_groups ADD COLUMN working_directory TEXT NOT NULL DEFAULT '' CHECK(length(working_directory) <= 4096)")
    // One admitted run per session. Pending tool calls keep their original directory across restarts and moves.
    // Historical attribution is presentation metadata. It never enters replayed provider messages.
    db.execute("""CREATE TABLE IF NOT EXISTS chat_message_times (
        session_id TEXT NOT NULL REFERENCES sessions(session_id) ON DELETE CASCADE,
        message_index INTEGER NOT NULL CHECK(message_index>=0),
        sent_at INTEGER NOT NULL,
        PRIMARY KEY(session_id, message_index)
    ) WITHOUT ROWID""")
    db.execute("""CREATE TABLE IF NOT EXISTS chat_reply_models (
        session_id TEXT NOT NULL REFERENCES sessions(session_id) ON DELETE CASCADE,
        message_index INTEGER NOT NULL CHECK(message_index>=0),
        model TEXT NOT NULL CHECK(length(model) BETWEEN 1 AND 256),
        PRIMARY KEY(session_id, message_index)
    ) WITHOUT ROWID""")
    db.execute("""CREATE TABLE IF NOT EXISTS session_project_runs (
        session_id TEXT PRIMARY KEY NOT NULL REFERENCES sessions(session_id) ON DELETE CASCADE,
        run_id TEXT NOT NULL,
        directory TEXT NOT NULL CHECK(length(directory) BETWEEN 1 AND 4096)
    ) WITHOUT ROWID""")
    if ("group_id" !in columns) db.execute("ALTER TABLE sessions ADD COLUMN group_id TEXT")
    db.execute("CREATE INDEX IF NOT EXISTS sessions_group_order ON sessions(group_id, pinned DESC, session_id DESC)")
}

fun normalizedSessionTitle(title: String?): String? {
    if (title == null || title.isEmpty()) return null
    val value = title.trim()
    require(value.isNotBlank() && value.codePointCount(0, value.length) <= SESSION_TITLE_LIMIT)
    HistoryCodec.requireUtf8(value)
    require(value.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() && it !in "\u200c\u200d" })
    return value
}

data class SessionListPage(val sessions: List<SessionPreview>, val cursor: String?, val hasMore: Boolean)

class SessionMetadataStore(private val database: AgentDatabase) {
    val characters = CharacterStore(database)
    val taskArchives = TaskArchiveStore(database)

    fun isDelegated(id: String): Boolean = database.access {
        database.connection.prepare("SELECT 1 FROM delegated_sessions WHERE session_id=?").use {
            it.bindText(1, id); it.step()
        }
    }

    fun newComposer(quick: Boolean): String = database.access {
        val id = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
        database.emptyComposers[id] = AgentDatabase.EmptyComposer(quick)
        id
    }

    /** Only an ID allocated for this attempt can be revoked on failure. */
    suspend fun openNewComposer(quick: Boolean, open: suspend (String) -> Unit): String {
        val id = newComposer(quick)
        try {
            open(id)
            return id
        } catch (failure: Throwable) {
            try { database.abandonUnopenedComposer(id) }
            catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private fun composerKind(id: String): Boolean? = database.access {
        database.emptyComposers[id]?.quick ?: database.connection.prepare("SELECT quick FROM chat_drafts WHERE session_id=?").use {
            it.bindText(1, id)
            if (it.step()) it.getLong(0) != 0L else null
        }
    }

    fun isDraft(id: String) = composerKind(id) != null || assistantDraft() == id
    fun isQuickDraft(id: String) = composerKind(id) == true || assistantDraft() == id

    /** A capture must have a durable target for interrupted tool recovery. */
    fun prepareCapture(id: String) = database.materializeComposer(id)

    fun assistantDraft(): String? = database.access {
        database.connection.prepare("SELECT session_id FROM assistant_draft WHERE slot=1").use {
            if (it.step()) it.getText(0) else null
        }
    }

    fun selectedChat(): String? = database.access {
        database.connection.prepare("""SELECT session_id FROM chat_selection JOIN sessions USING(session_id)
            WHERE slot=1 AND session_id NOT IN (SELECT session_id FROM delegated_sessions)""").use {
            if (it.step()) it.getText(0) else null
        }
    }

    /** Opening an older chat or viewing an archived task run must not promote, mutate activity time, pinning or group. */
    fun selectChat(id: String) = database.access {
        if (isQuickDraft(id)) return@access
        if (id in database.emptyComposers) {
            database.selectedComposer = id
            return@access
        }
        database.selectedComposer = null
        if (selectedChat() == id) return@access
        requireSession(id)
        require(!isDelegated(id))
        database.transaction {
            database.connection.prepare("INSERT OR REPLACE INTO chat_selection(slot,session_id) VALUES(1,?)").use {
                it.bindText(1, id); it.step(); Unit
            }
        }
    }

    /** Promote an archived task session into the regular chat list (on follow-up or explicit user action), inheriting its bound group when available. */
    fun promoteArchivedChat(sessionId: String, groupId: String? = null): Boolean = database.access {
        requireSession(sessionId)
        val row = database.connection.prepare("SELECT opened, group_id FROM task_archives WHERE session_id=?").use { q ->
            q.bindText(1, sessionId)
            if (q.step()) (q.getLong(0) == 1L) to (if (q.isNull(1)) null else q.getText(1)) else null
        } ?: return@access false
        if (row.first) return@access false
        val currentGroup = database.connection.prepare("SELECT group_id FROM sessions WHERE session_id=?").use { q ->
            q.bindText(1, sessionId)
            if (q.step() && !q.isNull(0)) q.getText(0) else null
        }
        val candidateGroup = groupId ?: row.second
        val resolvedGroup = if (currentGroup == null && candidateGroup != null && listGroups().any { it.id == candidateGroup }) {
            candidateGroup
        } else null
        database.transaction {
            database.connection.prepare("UPDATE task_archives SET opened=1 WHERE session_id=? AND opened=0").use {
                it.bindText(1, sessionId); it.step()
            }
            if (resolvedGroup != null) writeMembership(sessionId, resolvedGroup)
        }
        true
    }

    fun listGroups(): List<SessionGroup> = database.access {
        database.connection.prepare("SELECT group_id, name, sort_order, created_at, instructions, working_directory FROM session_groups ORDER BY sort_order, created_at, group_id").use { q ->
            buildList {
                while (q.step()) add(q.readGroup())
            }
        }
    }

    /** Membership belongs to a composer or saved session, independent of the current filter. */
    fun groupForSession(sessionId: String): SessionGroup? = database.access {
        database.emptyComposers[sessionId]?.let { composer ->
            return@access composer.groupId?.let { id -> listGroups().find { it.id == id } }
        }
        database.connection.prepare("""SELECT g.group_id,g.name,g.sort_order,g.created_at,g.instructions,g.working_directory
            FROM sessions s JOIN session_groups g ON s.group_id=g.group_id WHERE s.session_id=?""").use { q ->
            q.bindText(1, sessionId)
            if (q.step()) q.readGroup() else null
        }
    }

    private fun androidx.sqlite.SQLiteStatement.readGroup() =
        SessionGroup(getText(0), getText(1), getLong(2).toInt(), getLong(3), getText(4), getText(5))

    fun updateProject(expected: SessionGroup, raw: String, directory: String): Boolean = database.access {
        val value = normalizedProjectInstructions(raw)
        validateProjectDirectory(directory)
        val current = database.connection.prepare("""SELECT group_id, name, sort_order, created_at, instructions, working_directory
            FROM session_groups WHERE group_id=?""").use { q ->
            q.bindText(1, expected.id)
            if (q.step()) q.readGroup() else return@access false
        }
        if (current.instructions != expected.instructions || current.workingDirectory != expected.workingDirectory) return@access false
        if (current.instructions != value || current.workingDirectory != directory) database.transaction {
            database.connection.prepare("UPDATE session_groups SET instructions=?, working_directory=? WHERE group_id=?").use {
                it.bindText(1, value)
                it.bindText(2, directory)
                it.bindText(3, expected.id)
                it.step()
            }
        }
        true
    }

    fun rememberRunDirectory(sessionId: String, runId: String, directory: String) = database.access {
        validateProjectDirectory(directory)
        require(runId.isNotBlank() && directory.isNotEmpty())
        requireSession(sessionId)
        database.transaction {
            database.connection.prepare("INSERT OR REPLACE INTO session_project_runs(session_id, run_id, directory) VALUES(?,?,?)").use {
                it.bindText(1, sessionId)
                it.bindText(2, runId)
                it.bindText(3, directory)
                it.step()
            }
        }
        Unit
    }

    fun runDirectory(sessionId: String, runId: String): String = database.access {
        database.connection.prepare("SELECT directory FROM session_project_runs WHERE session_id=? AND run_id=?").use {
            it.bindText(1, sessionId)
            it.bindText(2, runId)
            if (it.step()) it.getText(0) else ""
        }
    }

    fun forgetRunDirectory(sessionId: String, runId: String) = database.transaction {
        database.connection.prepare("DELETE FROM session_project_runs WHERE session_id=? AND run_id=?").use {
            it.bindText(1, sessionId)
            it.bindText(2, runId)
            it.step()
        }
        Unit
    }

    fun createGroup(name: String): SessionGroup = createGroup(name, null)

    fun createGroup(name: String, sessionId: String?): SessionGroup =
        createGroupForSessions(name, setOfNotNull(sessionId))

    /** Commit the new folder and every selected membership together. */
    fun createGroupForSessions(name: String, sessionIds: Set<String>): SessionGroup = database.access {
        val value = normalizedSessionGroupName(name)
        val groups = listGroups()
        require(groups.size < SESSION_GROUP_LIMIT && groups.none { it.name.equals(value, ignoreCase = true) })
        val ids = sessionIds.toList()
        ids.forEach(::requireSession)
        val group = SessionGroup(java.util.UUID.randomUUID().toString(), value,
            (groups.lastOrNull()?.sortOrder ?: -1) + 1, System.currentTimeMillis())
        database.transaction {
            database.connection.prepare("INSERT INTO session_groups(group_id,name,sort_order,created_at) VALUES(?,?,?,?)").use {
                it.bindText(1, group.id)
                it.bindText(2, group.name)
                it.bindLong(3, group.sortOrder.toLong())
                it.bindLong(4, group.createdAt)
                it.step()
            }
            ids.forEach { writeMembership(it, group.id) }
        }
        group
    }

    fun renameGroup(groupId: String, name: String) = database.access {
        val value = normalizedSessionGroupName(name)
        val groups = listGroups()
        require(groups.any { it.id == groupId } && groups.none { it.id != groupId && it.name.equals(value, true) })
        database.transaction {
            database.connection.prepare("UPDATE session_groups SET name=? WHERE group_id=?").use {
                it.bindText(1, value)
                it.bindText(2, groupId)
                it.step()
            }
        }
        Unit
    }

    fun deleteGroup(groupId: String) = database.access {
        database.transaction {
            database.connection.prepare("UPDATE sessions SET group_id=NULL WHERE group_id=?").use {
                it.bindText(1, groupId)
                it.step()
            }
            database.connection.prepare("UPDATE task_archives SET group_id=NULL WHERE group_id=?").use {
                it.bindText(1, groupId)
                it.step()
            }
            database.connection.prepare("DELETE FROM session_groups WHERE group_id=?").use {
                it.bindText(1, groupId)
                it.step()
            }
        }
        database.emptyComposers.values.forEach { if (it.groupId == groupId) it.groupId = null }
        Unit
    }

    fun assignGroup(sessionId: String, groupId: String?) = assignGroupToSessions(setOf(sessionId), groupId)

    fun assignGroupToSessions(sessionIds: Set<String>, groupId: String?) = database.access {
        val ids = sessionIds.toList()
        require(ids.isNotEmpty())
        require(groupId == null || listGroups().any { it.id == groupId })
        val (temporary, saved) = ids.partition { it in database.emptyComposers }
        saved.forEach(::requireSession)
        if (saved.isNotEmpty()) database.transaction {
            saved.forEach {
                writeMembership(it, groupId)
                database.connection.prepare("UPDATE task_archives SET opened=1 WHERE session_id=? AND opened=0").use { q ->
                    q.bindText(1, it); q.step()
                }
            }
        }
        temporary.forEach { database.emptyComposers.getValue(it).groupId = groupId }
    }

    private fun writeMembership(sessionId: String, groupId: String?) {
        database.connection.prepare("UPDATE sessions SET group_id=? WHERE session_id=?").use {
            if (groupId == null) it.bindNull(1) else it.bindText(1, groupId)
            it.bindText(2, sessionId)
            it.step()
        }
    }

    fun hasSession(id: String): Boolean = database.access {
        !database.isSessionDeleted(id) && database.connection.prepare("SELECT 1 FROM sessions WHERE session_id=?").use {
            it.bindText(1, id); it.step()
        }
    }

    private fun requireSession(id: String) {
        database.materializeComposer(id)
        require(!database.isSessionDeleted(id))
        require(database.connection.prepare("SELECT 1 FROM sessions WHERE session_id=?").use { it.bindText(1, id); it.step() })
    }
    fun rename(id: String, title: String?) {
        val value = normalizedSessionTitle(title)
        update(id, "custom_title") { if (value == null) bindNull(1) else bindText(1, value) }
    }
    /** Called after an asynchronous suggestion. Keep user edits and newer history intact. */
    fun applyFirstTitle(id: String, revision: Long, title: String): Boolean = database.access {
        val value = requireNotNull(normalizedSessionTitle(title))
        if (visibleRevision(id, SessionGroupFilter.All) != revision || metadata(id).customTitle != null) false
        else {
            rename(id, value)
            true
        }
    }
    fun pin(id: String, pinned: Boolean) = update(id, "pinned") { bindLong(1, if (pinned) 1 else 0) }
    fun pinSessions(sessionIds: Set<String>, pinned: Boolean) = database.access {
        val ids = sessionIds.toList()
        require(ids.isNotEmpty() && ids.all(::isVisibleChat))
        database.transaction {
            database.connection.prepare("UPDATE sessions SET pinned=? WHERE session_id=?").use { statement ->
                for (id in ids) {
                    statement.bindLong(1, if (pinned) 1 else 0)
                    statement.bindText(2, id)
                    statement.step()
                    statement.reset()
                }
            }
        }
    }
    fun isVisibleChat(id: String): Boolean = visibleRevision(id, SessionGroupFilter.All) != null

    private fun update(id: String, column: String, bind: androidx.sqlite.SQLiteStatement.() -> Unit) = database.access {
        requireSession(id)
        database.transaction {
            database.connection.prepare("UPDATE sessions SET $column=? WHERE session_id=?").use {
                it.bind(); it.bindText(2, id); it.step()
            }
            database.connection.prepare("UPDATE task_archives SET opened=1 WHERE session_id=? AND opened=0").use {
                it.bindText(1, id); it.step()
            }
        }
    }
    internal fun metadata(id: String): SessionPreview = database.access {
        database.emptyComposers[id]?.let { return@access SessionPreview(id, null, groupId = it.groupId) }
        database.connection.prepare("SELECT ${textColumn("custom_title", SESSION_TITLE_LIMIT * 4)}, ${integerColumn("pinned")}, ${textColumn("group_id", 36)}, ${integerColumn("updated_at")} FROM sessions WHERE session_id=?").use {
            it.bindText(1, id)
            if (!it.step()) SessionPreview(id, null) else SessionPreview(id, null,
                if (it.isNull(0)) null else runCatching { normalizedSessionTitle(it.getText(0)) }.getOrNull(),
                it.getLong(1) == 1L, if (it.isNull(2)) null else it.getText(2),
                if (it.isNull(3)) null else it.getLong(3).takeIf { value -> value >= 0 })
        }
    }
    /** Recheck visibility after scanning and again when the user opens a result. */
    private fun visibleRevision(id: String, scope: SessionGroupFilter): Long? = database.access {
        database.connection.prepare("""SELECT group_id, revision FROM sessions WHERE session_id=?
            AND session_id NOT IN (SELECT session_id FROM delegated_sessions)
            AND session_id NOT IN (SELECT session_id FROM assistant_draft)
            AND session_id NOT IN (SELECT session_id FROM chat_drafts)
            AND session_id NOT IN (SELECT session_id FROM task_archives WHERE opened=0)""").use { q ->
            q.bindText(1, id)
            if (!q.step()) return@access null
            val visible = when (scope) {
                SessionGroupFilter.All -> true
                SessionGroupFilter.Ungrouped -> q.isNull(0)
                is SessionGroupFilter.Group -> !q.isNull(0) && q.getText(0) == scope.groupId
            }
            if (visible) q.getLong(1) else null
        }
    }

    fun containsMatch(hit: HistoryMatch, scope: SessionGroupFilter): Boolean =
        visibleRevision(hit.sessionId, scope) == hit.revision

    fun latestMessageMatch(id: String, query: String, scope: SessionGroupFilter,
        checkCancelled: () -> Unit = {}): HistoryMatch? {
        require(query.trim().length in 1..512)
        checkCancelled()
        if (visibleRevision(id, scope) == null) return null
        val hit = SqliteRunHistory.latestMatch(database, id, query.trim(), checkCancelled) ?: return null
        checkCancelled()
        return hit.takeIf { containsMatch(it, scope) }
    }

    /** Return session preview only when the session is an ordinary visible chat. */
    fun sessionPreviewIfVisible(id: String): SessionPreview? = database.access {
        if (visibleRevision(id, SessionGroupFilter.All) == null) null
        else database.sessionPreview(id)
    }

    /** Read a bounded transcript snapshot for a visible chat without acquiring a session writer. */
    fun readTranscript(
        id: String,
        maxRawMessages: Int = 80,
        fromEnd: Boolean = true,
        aroundQuery: String? = null,
        checkCancelled: () -> Unit = {},
    ): TranscriptSlice? {
        checkCancelled()
        if (visibleRevision(id, SessionGroupFilter.All) == null) return null
        val slice = SqliteRunHistory.readTranscript(database, id, maxRawMessages, fromEnd, aroundQuery, checkCancelled)
        checkCancelled()
        return slice.takeIf { visibleRevision(id, SessionGroupFilter.All) != null }
    }

    /** Scan bounded metadata rows, including old sessions outside the first visible page. */
    fun page(before: String? = null, query: String = "", limit: Int = 50,
             groupFilter: SessionGroupFilter = SessionGroupFilter.All): SessionListPage = database.access {
        require(limit in 1..100 && query.length <= 512)
        val filter = query.trim()
        val matchingGroups = if (filter.isEmpty()) emptySet() else listGroups().filter { it.name.contains(filter, true) }.map { it.id }.toSet()
        val pinned = before?.let { metadata(it).pinned } ?: true
        val membership = when (groupFilter) {
            SessionGroupFilter.All -> ""
            SessionGroupFilter.Ungrouped -> "AND group_id IS NULL"
            is SessionGroupFilter.Group -> "AND group_id = ?"
        }
        val result = mutableListOf<SessionPreview>()
        var cursor = before
        var more = false
        // One bounded projection for the drawer, not two extra cursor opens per row. Reject
        // malformed multi-chunk previews exactly as the individual reader does.
        val pageLimit = if (filter.isEmpty()) "LIMIT ${limit + 1}" else ""
        database.connection.prepare("""SELECT session_id, ${textColumn("custom_title", SESSION_TITLE_LIMIT * 4)},
            ${integerColumn("pinned")}, ${textColumn("group_id", 36)}, ${integerColumn("updated_at")},
            (SELECT ${blobColumn("p.bytes", SESSION_PREVIEW_BYTES)} FROM history_chunks p
             WHERE p.session_id=s.session_id AND p.name='$SESSION_PREVIEW_KEY' AND p.ordinal=0
             AND NOT EXISTS (SELECT 1 FROM history_chunks extra WHERE extra.session_id=p.session_id
                AND extra.name=p.name AND extra.ordinal<>0))
            FROM sessions s
            WHERE (? IS NULL OR pinned < ? OR (pinned = ? AND session_id < ?))
            AND session_id NOT IN (SELECT session_id FROM delegated_sessions)
            AND session_id NOT IN (SELECT session_id FROM assistant_draft)
            AND session_id NOT IN (SELECT session_id FROM chat_drafts)
            AND session_id NOT IN (SELECT session_id FROM task_archives WHERE opened=0)
            $membership ORDER BY pinned DESC, session_id DESC $pageLimit""").use { q ->
            if (before == null) q.bindNull(1) else q.bindText(1,before)
            q.bindLong(2, if (pinned) 1 else 0); q.bindLong(3, if (pinned) 1 else 0)
            q.bindText(4,before.orEmpty())
            if (groupFilter is SessionGroupFilter.Group) q.bindText(5, groupFilter.groupId)
            while (q.step()) {
                val preview = SessionPreview(q.getText(0),
                    if (q.isNull(5)) null else previewText(decodePreview(q.getBlob(5))),
                    if (q.isNull(1)) null else runCatching { normalizedSessionTitle(q.getText(1)) }.getOrNull(),
                    q.getLong(2) == 1L, if (q.isNull(3)) null else q.getText(3),
                    if (q.isNull(4)) null else q.getLong(4).takeIf { it >= 0 })
                val matches = filter.isEmpty() || preview.customTitle.orEmpty().contains(filter,true) ||
                    preview.text.orEmpty().contains(filter,true) || preview.groupId in matchingGroups
                if (matches && result.size == limit) { more = true; break }
                cursor = preview.sessionId
                if (matches) result += preview
            }
        }
        SessionListPage(result, cursor, more)
    }
}
