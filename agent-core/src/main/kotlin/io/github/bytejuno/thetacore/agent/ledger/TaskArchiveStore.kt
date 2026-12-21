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
        excerpt TEXT NOT NULL DEFAULT '' CHECK(length(excerpt) <= 500)
    )""")
    db.execute("CREATE INDEX IF NOT EXISTS task_archive_history ON task_archives(task_id,seq)")
    db.execute("CREATE INDEX IF NOT EXISTS task_archive_channels ON task_archives(channel,task_id,seq)")
    db.execute("CREATE INDEX IF NOT EXISTS task_archive_hidden ON task_archives(opened,session_id)")
}

data class TaskArchiveKey(val taskId: String, val name: String, val startedAt: Long, val channel: Boolean) {
    init {
        require(UUID.fromString(taskId).toString().equals(taskId, ignoreCase = true))
        require(name.isNotBlank() && name.length <= 120)
    }

    internal fun insert(db: SQLiteConnection, sessionId: String) {
        db.prepare("INSERT INTO task_archives(session_id,task_id,name,started_at,channel) VALUES(?,?,?,?,?)").use {
            it.bindText(1, sessionId); it.bindText(2, taskId); it.bindText(3, name); it.bindLong(4, startedAt)
            it.bindLong(5, if (channel) 1 else 0); it.step()
        }
    }
}

data class TaskArchiveItem(val seq: Long, val sessionId: String, val key: TaskArchiveKey, val excerpt: String)
data class TaskArchivePage(val items: List<TaskArchiveItem>, val next: Long?)
data class TaskChannelPreview(val id: String, val title: String, val count: Long, val lastAt: Long)

/** Each occurrence has its own model context. A channel only combines the visible results. */
class TaskArchiveStore internal constructor(private val database: AgentDatabase) {
    fun create(key: TaskArchiveKey): SqliteRunHistory =
        SqliteRunHistory.createArchived(database, "${key.startedAt}-${UUID.randomUUID()}", key)

    fun record(sessionId: String, summary: String) = database.access {
        val excerpt = summary.trim().take(500).dropLastWhile { it.isHighSurrogate() }
        if (excerpt.isEmpty()) return@access
        database.transaction {
            database.connection.prepare("UPDATE task_archives SET excerpt=? WHERE session_id=? AND excerpt=''").use {
                it.bindText(1, excerpt); it.bindText(2, sessionId); it.step(); Unit
            }
        }
    }

    fun channels(limit: Int = 101): List<TaskChannelPreview> = database.access {
        require(limit in 1..101)
        database.connection.prepare("""SELECT latest.task_id,latest.name,t.n,latest.started_at FROM task_archives latest
            JOIN (SELECT task_id,MAX(seq) AS last_seq,COUNT(*) AS n FROM task_archives WHERE channel=1 GROUP BY task_id) t
            ON latest.seq=t.last_seq ORDER BY latest.seq DESC LIMIT ?""").use { q ->
            q.bindLong(1, limit.toLong())
            buildList { while (q.step()) add(TaskChannelPreview(q.getText(0), q.getText(1), q.getLong(2), q.getLong(3))) }
        }
    }

    /** A stable cursor across arrivals and deletions, independent of the 50-row task book. */
    fun page(taskId: String? = null, channelOnly: Boolean = false, query: String = "", before: Long? = null,
        limit: Int = 40): TaskArchivePage = database.access {
        require(limit in 1..100 && query.length <= 256)
        val words = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        val where = buildString {
            if (taskId != null) append(" AND task_id=?")
            if (channelOnly) append(" AND channel=1")
        }
        database.connection.prepare("""SELECT seq,session_id,task_id,name,started_at,channel,excerpt
            FROM task_archives WHERE seq < ? $where ORDER BY seq DESC""").use { q ->
            q.bindLong(1, before ?: Long.MAX_VALUE)
            if (taskId != null) q.bindText(2, taskId)
            val rows = mutableListOf<TaskArchiveItem>()
            var more = false
            while (q.step()) {
                val name = q.getText(3)
                val excerpt = q.getText(6)
                if (words.any { !name.contains(it, true) && !excerpt.contains(it, true) }) continue
                if (rows.size == limit) { more = true; break }
                val key = TaskArchiveKey(q.getText(2), name, q.getLong(4), q.getLong(5) == 1L)
                rows += TaskArchiveItem(q.getLong(0), q.getText(1), key, excerpt)
            }
            TaskArchivePage(rows, if (more) rows.last().seq else null)
        }
    }
}
