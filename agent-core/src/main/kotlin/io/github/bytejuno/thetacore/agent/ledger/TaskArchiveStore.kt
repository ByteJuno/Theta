package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.SQLiteConnection
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import java.util.UUID

internal fun createTaskArchiveSchema(db: SQLiteConnection) {
    // A task may be renamed or removed independently. The conversation owns its archive row.
    db.execute("""CREATE TABLE IF NOT EXISTS task_archives (
        seq INTEGER PRIMARY KEY AUTOINCREMENT,
        session_id TEXT NOT NULL UNIQUE REFERENCES sessions(session_id) ON DELETE CASCADE,
        task_id TEXT NOT NULL,
        name TEXT NOT NULL CHECK(length(name) <= 120),
        started_at INTEGER NOT NULL,
        channel INTEGER NOT NULL CHECK(channel IN (0,1)),
        opened INTEGER NOT NULL DEFAULT 0 CHECK(opened IN (0,1)),
        excerpt TEXT NOT NULL DEFAULT '' CHECK(length(excerpt) <= 500),
        group_id TEXT,
        status TEXT NOT NULL DEFAULT '' CHECK(length(status) <= 32),
        changed INTEGER CHECK(changed IS NULL OR changed IN (0,1))
    )""")
    val columns = db.prepare("PRAGMA table_info(task_archives)").use { q ->
        buildSet { while (q.step()) add(q.getText(1)) }
    }
    if ("group_id" !in columns) db.execute("ALTER TABLE task_archives ADD COLUMN group_id TEXT")
    if ("status" !in columns) db.execute("ALTER TABLE task_archives ADD COLUMN status TEXT NOT NULL DEFAULT '' CHECK(length(status) <= 32)")
    if ("changed" !in columns) db.execute("ALTER TABLE task_archives ADD COLUMN changed INTEGER CHECK(changed IS NULL OR changed IN (0,1))")
    db.execute("CREATE INDEX IF NOT EXISTS task_archive_history ON task_archives(task_id,seq)")
    db.execute("CREATE INDEX IF NOT EXISTS task_archive_channels ON task_archives(channel,task_id,seq)")
    db.execute("CREATE INDEX IF NOT EXISTS task_archive_hidden ON task_archives(opened,session_id)")
    db.execute("CREATE INDEX IF NOT EXISTS task_archive_group ON task_archives(group_id,task_id,seq)")
}

data class TaskArchiveKey(
    val taskId: String,
    val name: String,
    val startedAt: Long,
    val channel: Boolean,
    val groupId: String? = null,
) {
    init {
        require(UUID.fromString(taskId).toString().equals(taskId, ignoreCase = true))
        require(name.isNotBlank() && name.length <= 120)
        require(groupId == null || (groupId.isNotBlank() && groupId.length <= 64))
    }

    internal fun insert(db: SQLiteConnection, sessionId: String) {
        db.prepare("INSERT INTO task_archives(session_id,task_id,name,started_at,channel,group_id) VALUES(?,?,?,?,?,?)").use {
            it.bindText(1, sessionId); it.bindText(2, taskId); it.bindText(3, name); it.bindLong(4, startedAt)
            it.bindLong(5, if (channel) 1 else 0)
            if (groupId == null) it.bindNull(6) else it.bindText(6, groupId)
            it.step()
        }
    }
}

data class TaskArchiveItem(
    val seq: Long,
    val sessionId: String,
    val key: TaskArchiveKey,
    val excerpt: String,
    val opened: Boolean = false,
    val status: String = "",
    val changed: Boolean? = null,
)
data class TaskArchivePage(val items: List<TaskArchiveItem>, val next: Long?)
data class TaskChannelPreview(
    val id: String,
    val title: String,
    val count: Long,
    val lastAt: Long,
    val groupId: String? = null,
    val latestExcerpt: String = "",
)

/** Each occurrence has its own model context by default. A channel combines visible results into one timeline. */
class TaskArchiveStore internal constructor(private val database: AgentDatabase) {
    fun create(key: TaskArchiveKey): SqliteRunHistory =
        SqliteRunHistory.createArchived(database, "${key.startedAt}-${UUID.randomUUID()}", key)

    /** Update (or insert) archive metadata when a scheduled task reuses an existing persistent session. */
    fun touchReusable(sessionId: String, key: TaskArchiveKey) = database.access {
        database.transaction {
            val exists = database.connection.prepare("SELECT 1 FROM task_archives WHERE session_id=?").use { q ->
                q.bindText(1, sessionId); q.step()
            }
            if (exists) {
                database.connection.prepare("UPDATE task_archives SET name=?,started_at=?,channel=?,group_id=? WHERE session_id=?").use {
                    it.bindText(1, key.name)
                    it.bindLong(2, key.startedAt)
                    it.bindLong(3, if (key.channel) 1 else 0)
                    if (key.groupId == null) it.bindNull(4) else it.bindText(4, key.groupId)
                    it.bindText(5, sessionId)
                    it.step()
                }
            } else {
                key.insert(database.connection, sessionId)
            }
        }
        Unit
    }

    /** Keep sidebar timeline placement and titles aligned when the user edits a scheduled task. */
    fun syncTaskMetadata(taskId: String, name: String, channel: Boolean, groupId: String?) = database.access {
        require(UUID.fromString(taskId).toString().equals(taskId, ignoreCase = true))
        require(name.isNotBlank() && name.length <= 120)
        require(groupId == null || (groupId.isNotBlank() && groupId.length <= 64))
        database.transaction {
            database.connection.prepare("UPDATE task_archives SET name=?,channel=?,group_id=? WHERE task_id=?").use {
                it.bindText(1, name)
                it.bindLong(2, if (channel) 1 else 0)
                if (groupId == null) it.bindNull(3) else it.bindText(3, groupId)
                it.bindText(4, taskId)
                it.step()
            }
        }
        Unit
    }

    fun record(sessionId: String, summary: String, status: String = "", changed: Boolean? = null) = database.access {
        val excerpt = summary.trim().take(500).dropLastWhile { it.isHighSurrogate() }
        val normalizedStatus = status.trim().take(32)
        if (excerpt.isEmpty() && normalizedStatus.isEmpty() && changed == null) return@access
        database.transaction {
            database.connection.prepare("""UPDATE task_archives
                SET excerpt=CASE WHEN ?<>'' THEN ? ELSE excerpt END,
                    status=CASE WHEN ?<>'' THEN ? ELSE status END,
                    changed=CASE WHEN ? IS NOT NULL THEN ? ELSE changed END
                WHERE session_id=?""").use {
                it.bindText(1, excerpt); it.bindText(2, excerpt)
                it.bindText(3, normalizedStatus); it.bindText(4, normalizedStatus)
                if (changed == null) { it.bindNull(5); it.bindNull(6) }
                else { val v = if (changed) 1L else 0L; it.bindLong(5, v); it.bindLong(6, v) }
                it.bindText(7, sessionId)
                it.step()
                Unit
            }
        }
    }

    fun forSession(sessionId: String, unpromotedOnly: Boolean = true): TaskArchiveItem? = database.access {
        val filter = if (unpromotedOnly) "AND opened=0" else ""
        database.connection.prepare("""SELECT seq,session_id,task_id,name,started_at,channel,excerpt,opened,group_id,status,changed
            FROM task_archives WHERE session_id=? $filter""").use { q ->
            q.bindText(1, sessionId)
            if (!q.step()) return@access null
            q.readItem()
        }
    }

    fun channels(limit: Int = 101, includeGrouped: Boolean = true): List<TaskChannelPreview> = database.access {
        require(limit in 1..101)
        val filter = if (includeGrouped) "channel=1 OR group_id IS NOT NULL" else "channel=1"
        database.connection.prepare("""SELECT latest.task_id,latest.name,t.n,latest.started_at,latest.group_id,latest.excerpt FROM task_archives latest
            JOIN (SELECT task_id,MAX(seq) AS last_seq,COUNT(*) AS n FROM task_archives WHERE $filter GROUP BY task_id) t
            ON latest.seq=t.last_seq ORDER BY latest.seq DESC LIMIT ?""").use { q ->
            q.bindLong(1, limit.toLong())
            buildList {
                while (q.step()) add(
                    TaskChannelPreview(
                        id = q.getText(0),
                        title = q.getText(1),
                        count = q.getLong(2),
                        lastAt = q.getLong(3),
                        groupId = if (q.isNull(4)) null else q.getText(4),
                        latestExcerpt = q.getText(5),
                    )
                )
            }
        }
    }

    /** Returns older unpromoted archived session IDs beyond [keepCount], never touching promoted, pinned, ATTENTION, or excluded sessions. */
    fun staleUnpromotedSessions(
        taskId: String,
        keepCount: Int,
        excludeSessionIds: Set<String> = emptySet(),
    ): List<String> = database.access {
        if (keepCount <= 0) return@access emptyList()
        require(UUID.fromString(taskId).toString().equals(taskId, ignoreCase = true))
        val ordered = database.connection.prepare("""SELECT a.session_id, a.status, s.pinned
            FROM task_archives a
            JOIN sessions s ON s.session_id = a.session_id
            WHERE a.task_id = ? AND a.opened = 0
            ORDER BY a.seq DESC""").use { q ->
            q.bindText(1, taskId)
            buildList {
                while (q.step()) add(Triple(q.getText(0), q.getText(1), q.getLong(2) == 1L))
            }
        }
        if (ordered.size <= keepCount) return@access emptyList()
        ordered.drop(keepCount)
            .filter { (sessionId, status, pinned) ->
                !pinned && status != "ATTENTION" && sessionId !in excludeSessionIds
            }
            .map { it.first }
    }

    /** A stable cursor across arrivals and deletions, independent of the 50-row task book. */
    fun page(taskId: String? = null, channelOnly: Boolean = false, query: String = "", before: Long? = null,
        limit: Int = 40, promotedOnly: Boolean = false): TaskArchivePage = database.access {
        require(limit in 1..100 && query.length <= 256)
        val words = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        val where = buildString {
            if (taskId != null) append(" AND task_id=?")
            if (channelOnly) append(" AND (channel=1 OR group_id IS NOT NULL)")
            if (promotedOnly) append(" AND opened=1")
        }
        database.connection.prepare("""SELECT seq,session_id,task_id,name,started_at,channel,excerpt,opened,group_id,status,changed
            FROM task_archives WHERE seq < ? $where ORDER BY seq DESC""").use { q ->
            q.bindLong(1, before ?: Long.MAX_VALUE)
            if (taskId != null) q.bindText(2, taskId)
            val rows = mutableListOf<TaskArchiveItem>()
            var more = false
            while (q.step()) {
                val item = q.readItem()
                if (words.any { !item.key.name.contains(it, true) && !item.excerpt.contains(it, true) }) continue
                if (rows.size == limit) { more = true; break }
                rows += item
            }
            TaskArchivePage(rows, if (more) rows.last().seq else null)
        }
    }

    private fun androidx.sqlite.SQLiteStatement.readItem(): TaskArchiveItem {
        val groupId = if (isNull(8)) null else getText(8)
        val changed = if (isNull(10)) null else getLong(10) == 1L
        val key = TaskArchiveKey(getText(2), getText(3), getLong(4), getLong(5) == 1L, groupId)
        return TaskArchiveItem(getLong(0), getText(1), key, getText(6), getLong(7) == 1L, getText(9), changed)
    }
}
