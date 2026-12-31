package io.github.bytejuno.thetacore.agent.memory

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.run.HistoryCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.Normalizer
import java.util.UUID

internal fun createMemorySchema(db: SQLiteConnection) {
    db.execute("""CREATE TABLE memories (
        id TEXT PRIMARY KEY NOT NULL, category TEXT NOT NULL, content TEXT NOT NULL,
        pinned INTEGER NOT NULL CHECK(pinned IN (0,1)), created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL, source_session_id TEXT,
        UNIQUE(category, content))""")
    db.execute("CREATE INDEX memory_recency ON memories(pinned DESC, updated_at DESC, id)")
    db.execute("CREATE TABLE memory_settings (id INTEGER PRIMARY KEY CHECK(id=1), enabled INTEGER NOT NULL CHECK(enabled IN (0,1)))")
    db.execute("INSERT INTO memory_settings VALUES(1,1)")
    upgradeMemorySchemaToV15(db)
}

internal fun createMemoryBlockHistorySchema(db: SQLiteConnection) {
    db.execute("""CREATE TABLE IF NOT EXISTS memory_block_history (
        snapshot_id INTEGER PRIMARY KEY AUTOINCREMENT,
        block_key TEXT NOT NULL REFERENCES memory_blocks(block_key) ON DELETE CASCADE,
        title TEXT NOT NULL, content TEXT NOT NULL CHECK(length(content)<=1200), updated_at INTEGER NOT NULL,
        source_session_id TEXT, revision INTEGER NOT NULL, byte_size INTEGER NOT NULL,
        created_at INTEGER NOT NULL, reason TEXT NOT NULL)""")
    db.execute("CREATE INDEX IF NOT EXISTS memory_block_history_order ON memory_block_history(block_key,revision DESC,snapshot_id DESC)")
}

internal fun upgradeMemorySchemaToV29(db: SQLiteConnection) {
    val columns = db.prepare("PRAGMA table_info(memory_blocks)").use { rows ->
        buildSet { while (rows.step()) add(rows.getText(1)) }
    }
    if ("revision" !in columns) db.execute("ALTER TABLE memory_blocks ADD COLUMN revision INTEGER NOT NULL DEFAULT 1")
    createMemoryBlockHistorySchema(db)
}

val CORE_BLOCK_KEYS = listOf("user_profile", "preferences", "active_context")
data class MemoryBlock(val key: String, val title: String, val content: String, val updatedAt: Long,
    val sourceSessionId: String? = null, val revision: Long = 0)
data class MemoryBlockHistory(val snapshotId: Long, val key: String, val title: String, val content: String,
    val updatedAt: Long, val sourceSessionId: String?, val revision: Long, val byteSize: Long,
    val createdAt: Long, val reason: String)

/** Idempotent because upgrades from pre-memory schemas create the latest schema first. */
internal fun upgradeMemorySchemaToV15(db: SQLiteConnection) {
    fun extend(table: String, columns: Map<String, String>) {
        val existing = db.prepare("PRAGMA table_info($table)").use { rows ->
            buildSet { while (rows.step()) add(rows.getText(1)) }
        }
        columns.filterKeys { it !in existing }.forEach { (name, type) -> db.execute("ALTER TABLE $table ADD COLUMN $name $type") }
    }
    extend("memories", linkedMapOf(
        "importance" to "INTEGER NOT NULL DEFAULT 3 CHECK(importance BETWEEN 1 AND 5)",
        "access_count" to "INTEGER NOT NULL DEFAULT 0", "last_accessed_at" to "INTEGER NOT NULL DEFAULT 0",
        "expires_at" to "INTEGER", "archived" to "INTEGER NOT NULL DEFAULT 0 CHECK(archived IN (0,1))"))
    extend("memory_settings", linkedMapOf("auto_extract" to "INTEGER NOT NULL DEFAULT 1 CHECK(auto_extract IN (0,1))",
        "last_extracted_at" to "INTEGER NOT NULL DEFAULT 0"))
    db.execute("""CREATE TABLE IF NOT EXISTS memory_blocks (
        block_key TEXT PRIMARY KEY NOT NULL CHECK(block_key IN ('user_profile','preferences','active_context')),
        title TEXT NOT NULL, content TEXT NOT NULL CHECK(length(content)<=1200), updated_at INTEGER NOT NULL,
        source_session_id TEXT, revision INTEGER NOT NULL DEFAULT 1)""")
    db.execute("""CREATE TABLE IF NOT EXISTS memory_extraction_cursors (session_id TEXT PRIMARY KEY NOT NULL,
        last_extracted_message_count INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL)""")
}

data class MemoryEntry(val id: String, val category: String, val content: String, val pinned: Boolean,
    val createdAt: Long, val updatedAt: Long, val sourceSessionId: String?, val importance: Int = 3,
    val accessCount: Long = 0, val lastAccessedAt: Long = 0, val expiresAt: Long? = null, val archived: Boolean = false)
internal fun MemoryEntry.active(nowMs: Long) = !archived && (expiresAt == null || expiresAt > nowMs)
data class MemoryUsage(val count: Int, val bytes: Long)
class MemoryCapacityException : IllegalArgumentException("Memory capacity reached")
class MemoryDisabledException : IllegalStateException("Memory is disabled")

/** Borrows the process-owned WAL/FULL database. All checks and mutations share its monitor;
 * expected validation failures occur BEFORE BEGIN and do not poison unrelated agent storage.
 * Source sessions are provenance, not ownership: deleting a chat never silently erases memory.
 */
class MemoryStore(private val database: AgentDatabase, private val clock: () -> Long = System::currentTimeMillis) {
    private val db get() = database.connection
    // SQLite casts text to blobs in the file encoding. The quota is always UTF-8.
    private val utf8Database by lazy(LazyThreadSafetyMode.NONE) { db.textValue("PRAGMA encoding") == "UTF-8" }
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    fun enabled(): Boolean = database.access { db.longValue("SELECT enabled FROM memory_settings WHERE id=1") == 1L }
    fun setEnabled(value: Boolean) = database.access {
        database.transaction { db.execute("UPDATE memory_settings SET enabled=${if (value) 1 else 0} WHERE id=1") }
        changed()
    }
    fun usage(): MemoryUsage = database.access { activeUsage(clock()) }
    private fun activeUsage(now: Long): MemoryUsage {
        if (!utf8Database) {
            val entries = activeEntries(now)
            return MemoryUsage(entries.size, entries.sumOf { it.bytes() })
        }
        return db.prepare("""SELECT count(*), coalesce(sum(length(CAST(category AS BLOB)) +
            length(CAST(content AS BLOB)) + coalesce(length(CAST(source_session_id AS BLOB)), 0)), 0)
            FROM memories WHERE $ACTIVE_ROWS""").use {
            it.bindLong(1, now)
            check(it.step())
            MemoryUsage(it.getLong(0).toInt(), it.getLong(1))
        }
    }
    fun categories(): List<String> = database.access {
        db.prepare("SELECT DISTINCT category FROM memories WHERE $ACTIVE_ROWS").use { rows ->
            rows.bindLong(1, clock())
            buildList { while (rows.step()) add(rows.getText(0)) }
        }.sortedWith(compareBy<String> { it.lowercase() }.thenBy { it })
    }
    fun get(id: String): MemoryEntry? = database.access {
        requireId(id)
        db.prepare("SELECT * FROM memories WHERE id=?").use { it.bindText(1, id); if (it.step()) it.entry() else null }
    }
    /** Literal substring matching (including '%' and '_'), bounded paging, stable ordering. */
    fun search(query: String = "", category: String? = null, limit: Int = 50, offset: Int = 0,
        requireEnabled: Boolean = false): List<MemoryEntry> = database.access {
        require(query.length <= MAX_QUERY_CHARS && HistoryCodec.isUtf8(query))
        require(limit in 1..100 && offset in 0..MAX_ENTRIES)
        val keyword = normalize(query)
        val filter = category?.let(::category)
        if (requireEnabled) checkEnabled()
        val now = clock()
        if (keyword.isBlank()) return@access activeEntries(now, filter, limit, offset)
        val entries = activeEntries(now, filter)
        val literal = entries.filter { it.content.contains(keyword, true) || it.category.contains(keyword, true) }
        val matches = if (MemoryRanker.semanticQuery(keyword)) (MemoryRanker.rank(entries, keyword, now) + literal).distinctBy { it.id }
            else literal
        matches.drop(offset).take(limit)
    }

    /** Same normalized category/content updates the existing ID. Omitted pinned preserves it.
     * An explicit edit cannot silently overwrite a second entry with matching content. */
    fun save(content: String, category: String = "general", pinned: Boolean? = null,
        sourceSessionId: String? = null, id: String? = null, requireEnabled: Boolean = false,
        importance: Int? = null, expiresAt: Long? = null, archived: Boolean? = null): MemoryEntry = database.access {
        val text = normalize(content)
        require(text.isNotBlank() && text.length <= MAX_CONTENT_CHARS && HistoryCodec.isUtf8(text) && '\u0000' !in text)
        val group = category(category)
        importance?.let { require(it in 1..5) }; expiresAt?.let { require(it >= 0) }
        sourceSessionId?.let { require(it.isNotBlank() && it.length <= 256 && HistoryCodec.isUtf8(it) && '\u0000' !in it) }
        if (requireEnabled) checkEnabled()
        val editing = id?.let { requireNotNull(get(it)) { "Memory no longer exists" } }
        val duplicate = duplicateEntry(group, text)
        require(editing == null || duplicate == null || duplicate.id == editing.id) { "Duplicate memory" }
        val previous = editing ?: duplicate
        val now = maxOf(0, clock(), previous?.updatedAt ?: 0)
        val entry = MemoryEntry(previous?.id ?: UUID.randomUUID().toString(), group, text,
            pinned ?: previous?.pinned ?: false, previous?.createdAt ?: now, now,
            if (editing != null) editing.sourceSessionId else sourceSessionId ?: previous?.sourceSessionId,
            importance ?: previous?.importance ?: 3, previous?.accessCount ?: 0, previous?.lastAccessedAt ?: 0,
            expiresAt ?: previous?.expiresAt, archived ?: previous?.archived ?: false)
        checkCapacity(entry, previous)
        database.transaction { writeEntry(entry) }
        changed(); entry
    }
    fun pin(id: String, pinned: Boolean) = database.access {
        val old = requireNotNull(get(id)) { "Memory no longer exists" }
        save(old.content, old.category, pinned, id = id)
    }
    fun delete(id: String, requireEnabled: Boolean = false): Boolean = database.access {
        requireId(id); if (requireEnabled) checkEnabled()
        if (get(id) == null) return@access false
        database.transaction { db.prepare("DELETE FROM memories WHERE id=?").use { it.bindText(1, id); it.step() } }
        changed(); true
    }
    fun clear() = database.access { database.transaction {
        db.execute("DELETE FROM memories"); db.execute("DELETE FROM memory_blocks"); db.execute("DELETE FROM memory_block_history")
    }; changed() }

    fun previewForget(query: String, includePreferences: Boolean): MemoryForgetPlan = database.access {
        val keyword = normalize(query)
        require(keyword.length in 2..MAX_QUERY_CHARS && HistoryCodec.isUtf8(keyword) && keyword.none(Char::isISOControl))
        val entries = db.prepare("SELECT * FROM memories ORDER BY id").use { cursor ->
            buildList {
                while (cursor.step()) {
                    val entry = cursor.entry()
                    if (entry.content.contains(keyword, true) || entry.category.equals(keyword, true)) {
                        add(entry.copy(accessCount = 0, lastAccessedAt = 0))
                    }
                }
            }
        }
        val blocks = blocks().mapNotNull { block ->
            if (block.key == "preferences" && !includePreferences) return@mapNotNull null
            val lines = block.content.lines().filter { it.contains(keyword, true) }
            lines.takeIf { it.isNotEmpty() }?.let { MemoryBlockRemoval(block, it) }
        }
        val history = CORE_BLOCK_KEYS.filter { includePreferences || it != "preferences" }
            .flatMap { blockHistory(it) }
            .filter { it.content.contains(keyword, true) }
        MemoryForgetPlan(keyword, includePreferences, entries, blocks, history)
    }

    fun forget(plan: MemoryForgetPlan, briefTexts: Collection<String> = emptyList(),
        requireEnabled: Boolean = false): Boolean = database.access {
        if (requireEnabled && !enabled()) return@access false
        if (previewForget(plan.query, plan.includePreferences) != plan) return@access false
        val texts = sequenceOf(plan.query) + plan.entries.asSequence().map { it.content } +
            plan.blocks.asSequence().flatMap { it.lines.asSequence() } +
            plan.history.asSequence().flatMap { snapshot ->
                sequenceOf(snapshot.content) + snapshot.content.lineSequence().filter { it.contains(plan.query, true) }
            } + briefTexts.asSequence()
        val fingerprints = texts.mapNotNull(::memoryFingerprint).toSet()
        val now = clock()
        database.transaction {
            db.prepare("DELETE FROM memory_suppression WHERE expires_at<=?").use { it.bindLong(1, now); it.step() }
            db.prepare("""INSERT INTO memory_suppression VALUES(?,?)
                ON CONFLICT(fingerprint) DO UPDATE SET expires_at=max(excluded.expires_at,expires_at)""").use { sql ->
                fingerprints.forEach { fingerprint ->
                    sql.bindText(1, fingerprint); sql.bindLong(2, now + MEMORY_SUPPRESSION_MS); sql.step(); sql.reset()
                }
            }
            plan.entries.forEach { removeEntry(it.id) }
            plan.history.forEach { snapshot ->
                db.prepare("DELETE FROM memory_block_history WHERE snapshot_id=?").use {
                    it.bindLong(1, snapshot.snapshotId); it.step()
                }
            }
            plan.blocks.forEach { removal ->
                val content = removal.contentAfterRemoval
                // Keep the parent row while unrelated versions exist. Cascading them would exceed the preview.
                if (content.isBlank() && blockHistory(removal.original.key, 1).isEmpty()) removeBlock(removal.original.key)
                else writeBlock(removal.original.copy(content = content.ifBlank { "" }, updatedAt = maxOf(now, removal.original.updatedAt),
                    revision = nextBlockRevision(removal.original)))
            }
        }
        changed()
        true
    }

    fun suppresses(text: String): Boolean = database.access {
        if (text.isBlank()) return@access false
        val now = clock()
        val active = db.prepare("SELECT 1 FROM memory_suppression WHERE expires_at>? LIMIT 1").use {
            it.bindLong(1, now); it.step()
        }
        if (!active) return@access false
        val fingerprints = sequenceOf(text).plus(text.lineSequence()).mapNotNull(::memoryFingerprint).distinct()
        db.prepare("SELECT 1 FROM memory_suppression WHERE fingerprint=? AND expires_at>?").use { stmt ->
            fingerprints.any { hash ->
                stmt.bindText(1, hash); stmt.bindLong(2, now); val found = stmt.step(); stmt.reset(); found
            }
        }
    }

    /** Keep the suppression test and the automated write under the same database lock. */
    fun <T : Any> writeExtracted(text: String, write: () -> T): T? = database.access {
        if (suppresses(text)) null else write()
    }

    /** A consistent enabled/content snapshot; search itself never changes recency. */
    fun promptEntries(): List<MemoryEntry> = database.access {
        if (!enabled()) emptyList() else search(limit = 100)
    }
    /** Enabled state, core blocks and retrieval are read under the same database monitor. */
    fun promptSnapshot(queryHint: String? = null): MemoryPrompt.TieredSnapshot = database.access {
        if (!enabled()) return@access MemoryPrompt.TieredSnapshot("", emptyList())
        val hint = queryHint?.take(MAX_QUERY_CHARS)?.dropLastWhile { it.isHighSurrogate() }
        // Use one ordered read and one expiry boundary for both tiers. The prompt
        // builder deduplicates IDs after the ranked cutoff, preserving pinned priority.
        val now = clock()
        val entries = if (hint.isNullOrBlank()) activeEntries(now, limit = 100) else {
            require(HistoryCodec.isUtf8(hint))
            val rows = activeEntries(now)
            rows.take(100).filter { it.pinned } + MemoryRanker.rank(rows, normalize(hint), now).take(30)
        }
        MemoryPrompt.tieredSnapshot(blocks(), entries)
    }
    fun findDuplicate(content: String, category: String = "general"): MemoryEntry? = database.access {
        val text = normalize(content); val group = category(category)
        if (!HistoryCodec.isUtf8(text) || '\u0000' in text) null else duplicateEntry(group, text)
    }
    // The uniqueness constraint includes archived and expired entries, even during undo.
    private fun duplicateEntry(group: String, text: String): MemoryEntry? =
        db.prepare("SELECT * FROM memories WHERE category=? AND content=?").use {
            it.bindText(1, group); it.bindText(2, text); if (it.step()) it.entry() else null
        }
    // Only page before ranking for a blank query. BM25 needs the entire active corpus,
    // including rows without hits, to preserve document frequency and average length.
    private fun activeEntries(now: Long, category: String? = null, limit: Int? = null, offset: Int = 0): List<MemoryEntry> {
        val sql = buildString {
            append("SELECT * FROM memories WHERE $ACTIVE_ROWS")
            if (category != null) append(" AND category=?")
            append(" ORDER BY pinned DESC,updated_at DESC,id")
            if (limit != null) append(" LIMIT ? OFFSET ?")
        }
        return db.prepare(sql).use { rows ->
            rows.bindLong(1, now)
            var index = 2
            if (category != null) rows.bindText(index++, category)
            if (limit != null) {
                rows.bindLong(index++, limit.toLong())
                rows.bindLong(index, offset.toLong())
            }
            buildList { while (rows.step()) add(rows.entry()) }
        }
    }
    fun rankForQuery(query: String, limit: Int = 20, nowMs: Long = clock(), category: String? = null,
        requireEnabled: Boolean = false): List<MemoryEntry> = database.access {
        require(query.length <= MAX_QUERY_CHARS && HistoryCodec.isUtf8(query) && limit in 1..100)
        if (requireEnabled) checkEnabled()
        val filter = category?.let(::category)
        val keyword = normalize(query)
        if (keyword.isBlank()) activeEntries(nowMs, filter, limit)
        else MemoryRanker.rank(activeEntries(nowMs, filter), keyword, nowMs).take(limit)
    }
    fun update(id: String, content: String? = null, category: String? = null, pinned: Boolean? = null,
        importance: Int? = null, expiresAt: Long? = null, clearExpiry: Boolean = false,
        requireEnabled: Boolean = false): MemoryEntry = database.access {
        if (requireEnabled) checkEnabled()
        val old = requireNotNull(get(id)) { "Memory no longer exists" }
        require(!clearExpiry || expiresAt == null)
        val entry = old.copy(content = content?.let(::normalize) ?: old.content,
            category = category?.let(::category) ?: old.category, pinned = pinned ?: old.pinned,
            importance = importance ?: old.importance, expiresAt = if (clearExpiry) null else expiresAt ?: old.expiresAt,
            updatedAt = maxOf(old.updatedAt, clock()))
        validateEntry(entry); checkCapacity(entry, old)
        database.transaction { writeEntry(entry) }; changed(); entry
    }
    fun archive(id: String, archived: Boolean = true): MemoryEntry = database.access {
        val old = requireNotNull(get(id)); val entry = old.copy(archived = archived)
        checkCapacity(entry, old); database.transaction { writeEntry(entry) }; changed(); entry
    }
    fun unarchive(id: String) = archive(id, false)
    fun recordAccess(ids: Collection<String>, nowMs: Long = clock()) = database.access {
        ids.forEach(::requireId); require(nowMs >= 0)
        if (ids.isNotEmpty()) database.transaction { ids.distinct().forEach { id ->
            db.prepare("UPDATE memories SET access_count=access_count+1,last_accessed_at=? WHERE id=?").use {
                it.bindLong(1, nowMs); it.bindText(2, id); it.step()
            }
        } }
    }
    fun pruneExpired(nowMs: Long = clock()): Int = database.access {
        val ids = db.prepare("SELECT id FROM memories WHERE expires_at<=?").use { rows ->
            rows.bindLong(1, nowMs)
            buildList { while (rows.step()) add(rows.getText(0)) }
        }
        if (ids.isNotEmpty()) { database.transaction { ids.forEach(::removeEntry) }; changed() }; ids.size
    }
    fun autoExtractEnabled(): Boolean = database.access { db.longValue("SELECT auto_extract FROM memory_settings WHERE id=1") == 1L }
    fun setAutoExtractEnabled(value: Boolean) = database.access {
        database.transaction { db.prepare("UPDATE memory_settings SET auto_extract=? WHERE id=1").use {
            it.bindLong(1, if (value) 1 else 0); it.step()
        } }; changed()
    }
    fun blocks(): List<MemoryBlock> = database.access { CORE_BLOCK_KEYS.mapNotNull(::getBlock) }
    fun getBlock(key: String): MemoryBlock? = database.access {
        require(key in CORE_BLOCK_KEYS)
        db.prepare("SELECT * FROM memory_blocks WHERE block_key=?").use {
            it.bindText(1, key)
            if (!it.step()) null else MemoryBlock(it.getText(0), it.getText(1), it.getText(2), it.getLong(3),
                if (it.isNull(4)) null else it.getText(4), it.getLong(5))
        }
    }
    fun blockHistory(key: String, limit: Int = MAX_BLOCK_HISTORY_VERSIONS): List<MemoryBlockHistory> = database.access {
        require(key in CORE_BLOCK_KEYS); require(limit in 1..MAX_BLOCK_HISTORY_VERSIONS)
        db.prepare("""SELECT snapshot_id,block_key,title,content,updated_at,source_session_id,revision,byte_size,created_at,reason
            FROM memory_block_history WHERE block_key=? ORDER BY revision DESC,snapshot_id DESC LIMIT ?""").use { rows ->
            rows.bindText(1, key); rows.bindLong(2, limit.toLong())
            buildList { while (rows.step()) add(rows.history()) }
        }
    }
    fun saveBlock(key: String, content: String, title: String? = null, sourceSessionId: String? = null,
        requireEnabled: Boolean = false, reason: String = "update"): MemoryBlock = database.access {
        require(key in CORE_BLOCK_KEYS); if (requireEnabled) checkEnabled()
        val text = normalize(content)
        require(text.length <= MAX_BLOCK_CHARS && HistoryCodec.isUtf8(text) && '\u0000' !in text)
        validateSource(sourceSessionId)
        val old = getBlock(key); val label = title?.let(::normalize) ?: old?.title ?: key
        require(label.isNotBlank() && label.length <= 120 && HistoryCodec.isUtf8(label) && label.none(Char::isISOControl))
        val source = sourceSessionId ?: old?.sourceSessionId
        if (old != null && old.title == label && old.content == text && old.sourceSessionId == source) return@access old
        val block = MemoryBlock(key, label, text, maxOf(0, clock(), old?.updatedAt ?: 0), source,
            old?.let(::nextBlockRevision) ?: 1L)
        database.transaction {
            if (old != null) recordBlockHistory(old, reason)
            writeBlock(block)
        }
        changed(); block
    }
    /** Learned edits, including a suggested empty value, can be undone from local history.
     * Only an explicit clear operation may purge the history of a section. */
    fun applyLearnedBlock(key: String, expected: MemoryBlock?, content: String, session: String?): MemoryBlock? =
        database.access {
            if (getBlock(key) != expected || suppresses(content)) return@access null
            if (content.isBlank() && expected?.content.isNullOrBlank()) return@access null
            saveBlock(key, content, sourceSessionId = session, requireEnabled = true, reason = "learned")
        }

    /** Compare and save under the same database lock, even when extraction updates the open editor. */
    fun editBlock(key: String, original: String?, draft: String): Boolean = database.access {
        if (getBlock(key)?.content != original) return@access false
        if (draft.isBlank()) clearBlock(key) else saveBlock(key, draft, reason = "manual_edit")
        true
    }
    /** Restores a selected local snapshot only if the editor still sees the expected revision. */
    fun rollbackBlock(key: String, snapshotId: Long, expectedCurrentRevision: Long): Boolean = database.access {
        require(key in CORE_BLOCK_KEYS)
        val current = getBlock(key) ?: return@access false
        if (current.revision != expectedCurrentRevision) return@access false
        val target = blockHistory(key, MAX_BLOCK_HISTORY_VERSIONS).firstOrNull { it.snapshotId == snapshotId }
            ?: return@access false
        val restored = current.copy(title = target.title, content = target.content,
            updatedAt = maxOf(clock(), current.updatedAt), sourceSessionId = target.sourceSessionId,
            revision = nextBlockRevision(current))
        database.transaction { recordBlockHistory(current, "rollback"); writeBlock(restored) }
        changed(); true
    }
    fun clearBlock(key: String, requireEnabled: Boolean = false) = database.access {
        require(key in CORE_BLOCK_KEYS); if (requireEnabled) checkEnabled()
        database.transaction { removeBlock(key) }; changed()
    }
    fun extractionCursor(sessionId: String): Int = database.access {
        validateSource(sessionId)
        db.prepare("SELECT last_extracted_message_count FROM memory_extraction_cursors WHERE session_id=?").use {
            it.bindText(1, sessionId); if (it.step()) it.getLong(0).toInt() else 0
        }
    }
    fun setExtractionCursor(sessionId: String, messageCount: Int) = database.access {
        validateSource(sessionId); require(messageCount >= 0)
        database.transaction {
            db.prepare("""INSERT INTO memory_extraction_cursors VALUES(?,?,?) ON CONFLICT(session_id) DO UPDATE SET
                last_extracted_message_count=max(last_extracted_message_count,excluded.last_extracted_message_count),updated_at=excluded.updated_at""").use {
                it.bindText(1, sessionId); it.bindLong(2, messageCount.toLong()); it.bindLong(3, clock()); it.step()
            }
            db.prepare("UPDATE memory_settings SET last_extracted_at=? WHERE id=1").use { it.bindLong(1, clock()); it.step() }
        }
    }
    /** Undo compares the saved state before restoring, so it cannot clobber a subsequent edit. */
    fun restoreEntry(expected: MemoryEntry?, previous: MemoryEntry?): Boolean = database.access {
        val id = requireNotNull(expected?.id ?: previous?.id); val current = get(id)
        if (current?.copy(accessCount = 0, lastAccessedAt = 0) != expected?.copy(accessCount = 0, lastAccessedAt = 0)) return@access false
        if (previous != null && suppresses(previous.content)) return@access false
        previous?.let { validateEntry(it); checkCapacity(it, current) }
        database.transaction { if (previous == null) removeEntry(id) else writeEntry(previous) }; changed(); true
    }
    fun restoreBlock(key: String, expected: MemoryBlock?, previous: MemoryBlock?): Boolean = database.access {
        val current = getBlock(key)
        if (current != expected || previous != null && (previous.key != key || suppresses(previous.content))) return@access false
        database.transaction {
            if (previous == null) removeBlock(key)
            else {
                if (current != null) recordBlockHistory(current, "undo")
                writeBlock(previous.copy(
                    updatedAt = maxOf(clock(), current?.updatedAt ?: 0, previous.updatedAt),
                    revision = nextBlockRevision(current ?: previous)))
            }
        }
        changed(); true
    }
    private fun validateSource(value: String?) { value?.let {
        require(it.isNotBlank() && it.length <= 256 && HistoryCodec.isUtf8(it) && '\u0000' !in it)
    } }
    private fun validateEntry(entry: MemoryEntry) {
        requireId(entry.id); category(entry.category); validateSource(entry.sourceSessionId)
        require(entry.content.isNotBlank() && entry.content.length <= MAX_CONTENT_CHARS && HistoryCodec.isUtf8(entry.content) && '\u0000' !in entry.content)
        require(entry.importance in 1..5 && (entry.expiresAt == null || entry.expiresAt >= 0))
        val duplicate = duplicateEntry(entry.category, entry.content)
        require(duplicate == null || duplicate.id == entry.id) { "Duplicate memory" }
    }
    private fun checkCapacity(entry: MemoryEntry, previous: MemoryEntry?) {
        val now = clock()
        val usage = activeUsage(now)
        val oldActive = previous?.takeIf { it.active(now) }; val newActive = entry.takeIf { it.active(now) }
        if (usage.count - (if (oldActive == null) 0 else 1) + (if (newActive == null) 0 else 1) > MAX_ENTRIES ||
            usage.bytes - (oldActive?.bytes() ?: 0) + (newActive?.bytes() ?: 0) > MAX_TOTAL_BYTES) throw MemoryCapacityException()
    }
    private fun writeEntry(entry: MemoryEntry) {
        db.prepare("""INSERT INTO memories(id,category,content,pinned,created_at,updated_at,source_session_id,importance,access_count,last_accessed_at,expires_at,archived)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET category=excluded.category,content=excluded.content,
            pinned=excluded.pinned,created_at=excluded.created_at,updated_at=excluded.updated_at,source_session_id=excluded.source_session_id,
            importance=excluded.importance,access_count=excluded.access_count,last_accessed_at=excluded.last_accessed_at,expires_at=excluded.expires_at,archived=excluded.archived""").use {
            it.bindText(1, entry.id); it.bindText(2, entry.category); it.bindText(3, entry.content); it.bindLong(4, if (entry.pinned) 1 else 0)
            it.bindLong(5, entry.createdAt); it.bindLong(6, entry.updatedAt); it.nullableText(7, entry.sourceSessionId)
            it.bindLong(8, entry.importance.toLong()); it.bindLong(9, entry.accessCount); it.bindLong(10, entry.lastAccessedAt)
            if (entry.expiresAt == null) it.bindNull(11) else it.bindLong(11, entry.expiresAt)
            it.bindLong(12, if (entry.archived) 1 else 0); it.step()
        }
    }
    private fun writeBlock(block: MemoryBlock) {
        db.prepare("""INSERT INTO memory_blocks(block_key,title,content,updated_at,source_session_id,revision) VALUES(?,?,?,?,?,?) ON CONFLICT(block_key) DO UPDATE SET
            title=excluded.title,content=excluded.content,updated_at=excluded.updated_at,source_session_id=excluded.source_session_id,
            revision=excluded.revision""").use {
            it.bindText(1, block.key); it.bindText(2, block.title); it.bindText(3, block.content); it.bindLong(4, block.updatedAt)
            it.nullableText(5, block.sourceSessionId); it.bindLong(6, block.revision); it.step()
        }
    }
    private fun removeEntry(id: String) { db.prepare("DELETE FROM memories WHERE id=?").use { it.bindText(1, id); it.step() } }
    private fun removeBlock(key: String) {
        removeBlockHistory(key)
        db.prepare("DELETE FROM memory_blocks WHERE block_key=?").use { it.bindText(1, key); it.step() }
    }
    private fun removeBlockHistory(key: String) {
        db.prepare("DELETE FROM memory_block_history WHERE block_key=?").use { it.bindText(1, key); it.step() }
    }
    private fun recordBlockHistory(block: MemoryBlock, reason: String) {
        val safeReason = reason.trim().take(64).ifBlank { "manual_edit" }
        db.prepare("""INSERT INTO memory_block_history(block_key,title,content,updated_at,source_session_id,revision,byte_size,created_at,reason)
            VALUES(?,?,?,?,?,?,?,?,?)""").use {
            it.bindText(1, block.key); it.bindText(2, block.title); it.bindText(3, block.content); it.bindLong(4, block.updatedAt)
            it.nullableText(5, block.sourceSessionId); it.bindLong(6, block.revision)
            it.bindLong(7, block.content.toByteArray(Charsets.UTF_8).size.toLong())
            it.bindLong(8, maxOf(0, clock(), block.updatedAt)); it.bindText(9, safeReason); it.step()
        }
        db.prepare("""DELETE FROM memory_block_history WHERE block_key=? AND snapshot_id NOT IN
            (SELECT snapshot_id FROM memory_block_history WHERE block_key=? ORDER BY revision DESC,snapshot_id DESC LIMIT ?)""").use {
            it.bindText(1, block.key); it.bindText(2, block.key); it.bindLong(3, MAX_BLOCK_HISTORY_VERSIONS.toLong()); it.step()
        }
    }
    private fun nextBlockRevision(block: MemoryBlock): Long =
        Math.incrementExact(block.revision)
    private fun SQLiteStatement.nullableText(index: Int, value: String?) { if (value == null) bindNull(index) else bindText(index, value) }
    private fun checkEnabled() { if (!enabled()) throw MemoryDisabledException() }
    private fun changed() { revision.value += 1 }
    private fun SQLiteStatement.entry() = MemoryEntry(getText(0), getText(1), getText(2), getLong(3) == 1L,
        getLong(4), getLong(5), if (isNull(6)) null else getText(6), getLong(7).toInt(), getLong(8), getLong(9),
        if (isNull(10)) null else getLong(10), getLong(11) == 1L)
    private fun SQLiteStatement.history() = MemoryBlockHistory(getLong(0), getText(1), getText(2), getText(3), getLong(4),
        if (isNull(5)) null else getText(5), getLong(6), getLong(7), getLong(8), getText(9))
    private fun MemoryEntry.bytes(): Long = listOf(category, content, sourceSessionId.orEmpty()).sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() }
    companion object {
        private const val ACTIVE_ROWS = "archived=0 AND (expires_at IS NULL OR expires_at>?)"
        const val MAX_CONTENT_CHARS = 2000
        const val MAX_QUERY_CHARS = 200
        const val MAX_BLOCK_CHARS = 1200
        const val MAX_BLOCK_HISTORY_VERSIONS = 10
        const val MAX_ENTRIES = 1000
        const val MAX_TOTAL_BYTES = 1024 * 1024L
        val CORE_BLOCK_KEYS = io.github.bytejuno.thetacore.agent.memory.CORE_BLOCK_KEYS
        fun normalize(value: String): String = Normalizer.normalize(value.trim().replace("\r\n", "\n"), Normalizer.Form.NFC)
        private fun category(value: String): String = normalize(value).also {
            require(it.isNotBlank() && it.length <= 64 && HistoryCodec.isUtf8(it) && it.none(Char::isISOControl))
        }
        private fun requireId(id: String) { require(id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))) }
    }
}
