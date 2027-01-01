package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import io.github.bytejuno.thetacore.agent.run.HistoryCodec
import io.github.bytejuno.thetacore.agent.run.SummaryWorkspace
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.agent.run.readSessionPreview
import io.github.bytejuno.thetacore.agent.run.checkedSessionDirectory
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.StandardOpenOption.READ

internal enum class SqliteInitStage { AFTER_PROVENANCE, AFTER_OPEN, BEFORE_SCHEMA_COMMIT, AFTER_SCHEMA_COMMIT, AFTER_CHECKPOINT, AFTER_ESTABLISHED }

/** One database for agent persistence. Schema versions belong to the database, not a feature.
 * History tables can be added by a later version; there is deliberately no JSON import path.
 * SQLite's transaction lock is short-lived; the OS lock additionally excludes a second host
 * writer for this entire open lifetime, across both instances and processes.
 */
class AgentDatabase private constructor(
    internal val connection: SQLiteConnection,
    private val channel: FileChannel,
    private val lock: FileLock,
    private val identity: Path,
) : Closeable {
    @Volatile private var closed = false
    @Volatile private var uncertain = false
    private val sessions = mutableSetOf<String>()
    // Empty composers have an identity for pickers and async callbacks, but no SQLite rows.
    // Only IDs issued here can be materialized. Never upsert an arbitrary stale/deleted ID.
    internal class EmptyComposer(val quick: Boolean, var groupId: String? = null)
    // A displayed page, entry handle or pending picker keeps its original ID alive.
    // Abandoning an untouched page does not retain an ever-growing list of IDs.
    internal val emptyComposers = java.util.WeakHashMap<String, EmptyComposer>()
    internal var selectedComposer: String? = null

    internal fun materializeComposer(id: String) = access {
        if (id in emptyComposers) transaction { materializeComposerInTransaction(id) }
    }

    // Only the allocator can abandon an unpublished ID. Do not revoke an existing
    // editor or picker just because a second attempt to select its ID failed.
    internal fun abandonUnopenedComposer(id: String) = access {
        if (id in emptyComposers && id !in sessions && selectedComposer != id &&
            id !in sessionOwnerPins && ownerPins == sessionOwnerPins.values.sum() &&
            composerSubmissions.keys.none { it.first == id }) {
            // Materialization removes the ID under this same monitor before writing any rows.
            emptyComposers.remove(id)
        }
    }

    internal fun materializeComposerInTransaction(id: String) {
        val composer = emptyComposers.remove(id) ?: return
        insertComposerInTransaction(id, composer)
    }

    // The caller must hold the database monitor until both SQLite and the in-memory
    // composer have been published. The invocation store permits retry after rollback.
    internal fun insertComposerInTransaction(id: String, composer: EmptyComposer) {
        check(!isSessionDeleted(id))
        io.github.bytejuno.thetacore.agent.run.SqliteRunHistory.insertEmptyHistory(this, id) {}
        connection.prepare("INSERT INTO chat_drafts(session_id,quick) VALUES(?,?)").use {
            it.bindText(1, id); it.bindLong(2, if (composer.quick) 1L else 0L); it.step()
        }
        composer.groupId?.let { group ->
            connection.prepare("UPDATE sessions SET group_id=? WHERE session_id=?").use {
                it.bindText(1, group); it.bindText(2, id); it.step()
            }
        }
        if (!composer.quick && selectedComposer == id) {
            connection.prepare("INSERT OR REPLACE INTO chat_selection(slot,session_id) VALUES(1,?)").use {
                it.bindText(1, id); it.step()
            }
        }
    }
    internal val composerSubmissions = mutableMapOf<Pair<String, String>, Int>()
    private var ledgerBound = false
    private var ownerPins = 0
    private val sessionOwnerPins = mutableMapOf<String, Int>()
    @Synchronized internal fun retainOwner(sessionId: String? = null) {
        ready()
        ownerPins++
        if (sessionId != null) sessionOwnerPins[sessionId] = (sessionOwnerPins[sessionId] ?: 0) + 1
    }
    @Synchronized internal fun releaseOwner(sessionId: String? = null) {
        check(ownerPins > 0)
        ownerPins--
        if (sessionId != null) {
            val remaining = (sessionOwnerPins[sessionId] ?: 0) - 1
            check(remaining >= 0)
            if (remaining == 0) sessionOwnerPins.remove(sessionId) else sessionOwnerPins[sessionId] = remaining
        }
    }

    /** Scratch namespaces are database-local and keyed by encoded identity, never raw session IDs. */
    @Synchronized internal fun summaryDirectory(sessionId: String): Path {
        ready(); check(sessionId in sessions)
        val directory = scratchPath(sessionId)
        checkedSessionDirectory(directory.resolve("summary-tmp"), allowMissing = true)
        Files.createDirectories(directory)
        return checkedSessionDirectory(directory)
    }
    private fun scratchPath(sessionId: String): Path {
        val key = MessageDigest.getInstance("SHA-256").digest(sessionId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return summaryRoot(identity).resolve(key)
    }
    internal fun cleanSessionScratch(sessionId: String) {
        SummaryWorkspace.cleanExisting(scratchPath(sessionId))
    }
    internal fun ready() { if (closed || uncertain) throw StoreException("Database closed or uncertain; reopen and cold recover", uncertain) }
    @Synchronized internal fun bindLedger() { ready(); check(!ledgerBound); ledgerBound = true }
    @Synchronized internal fun releaseLedger() { ledgerBound = false }
    @Synchronized internal fun bindSession(id: String) {
        ready()
        require(id.isNotBlank()); HistoryCodec.requireUtf8(id)
        check(!isSessionDeleted(id)) { "Session has been deleted" }
        check(sessions.add(id)) { "Session already open" }
    }
    internal fun isSessionDeleted(id: String): Boolean =
        connection.prepare("SELECT 1 FROM deleted_sessions WHERE session_id=?").use {
            it.bindDeletionKey(id); it.step()
        }
    private fun SQLiteStatement.bindDeletionKey(id: String) {
        if (HistoryCodec.isUtf8(id)) bindText(1, id) else {
            val units = ByteBuffer.allocate(Math.multiplyExact(id.length, Char.SIZE_BYTES))
            units.asCharBuffer().put(id)
            bindBlob(1, units.array())
        }
    }
    internal fun markSessionDeleted(id: String) = connection.prepare("INSERT INTO deleted_sessions(session_id) VALUES(?)").use {
        it.bindDeletionKey(id); it.step(); emptyComposers.remove(id); Unit
    }
    @Synchronized internal fun checkSessionDeletion(id: String) {
        ready()
        require(id.isNotBlank())
        val unscopedPins = ownerPins - sessionOwnerPins.values.sum()
        check(id !in sessions && (sessionOwnerPins[id] ?: 0) == 0 && unscopedPins == 0) {
            "Close session handles and active runs before deletion"
        }
    }
    @Synchronized internal fun releaseSession(id: String) { sessions.remove(id) }
    @Synchronized internal fun <T> access(block: () -> T): T { ready(); return block() }
    @Synchronized internal fun poison() { uncertain = true }
    @Synchronized internal fun <T> transaction(block: () -> T): T {
        ready()
        var begun = false
        try {
            connection.execute("BEGIN IMMEDIATE"); begun = true
            connection.verifyWriteConfiguration()
            val result = block()
            connection.execute("COMMIT"); begun = false
            return result
        } catch (error: Throwable) {
            if (begun) runCatching { connection.execute("ROLLBACK") }
            uncertain = true
            throw error
        }
    }
    @Synchronized override fun close() {
        if (closed) return
        check(ownerPins == 0) { "Cannot close database with an active run or summary spool" }
        closed = true
        try { connection.close() } finally {
            try { lock.release() } finally {
                try { channel.close() } finally { synchronized(writers) { writers.remove(identity) } }
            }
        }
    }

    /** Bounded host session index; contents stay in the existing shared history tables. */
    fun sessionIds(before: String? = null, limit: Int = 50): List<String> = access {
        require(limit in 1..100)
        connection.prepare("""SELECT session_id FROM sessions WHERE (? IS NULL OR session_id < ?)
            AND session_id NOT IN (SELECT session_id FROM delegated_sessions)
            AND session_id NOT IN (SELECT session_id FROM assistant_draft)
            AND session_id NOT IN (SELECT session_id FROM chat_drafts)
            AND session_id NOT IN (SELECT session_id FROM task_archives WHERE opened=0)
            ORDER BY session_id DESC LIMIT ?""").use { q ->
            if (before == null) { q.bindNull(1); q.bindNull(2) }
            else { q.bindText(1, before); q.bindText(2, before) }
            q.bindLong(3, limit.toLong())
            buildList { while (q.step()) add(q.getText(0)) }
        }
    }

    fun sessionPreviews(before: String? = null, limit: Int = 50): List<SessionPreview> = access {
        sessionIds(before, limit).map { readSessionPreview(it) }
    }

    fun sessionPreview(sessionId: String): SessionPreview = readSessionPreview(sessionId)

    /** Maintenance selects actual activity recency across the entire non-deleted session index. */
    fun recentSessionPreviews(limit: Int = 5): List<SessionPreview> = access {
        require(limit in 1..100)
        connection.prepare("""SELECT session_id FROM sessions WHERE session_id NOT IN (SELECT session_id FROM deleted_sessions)
            AND session_id NOT IN (SELECT session_id FROM delegated_sessions)
            AND session_id NOT IN (SELECT session_id FROM assistant_draft)
            AND session_id NOT IN (SELECT session_id FROM chat_drafts)
            AND session_id NOT IN (SELECT session_id FROM task_archives)
            ORDER BY updated_at DESC,session_id DESC LIMIT ?""").use { rows ->
            rows.bindLong(1, limit.toLong())
            buildList { while (rows.step()) add(readSessionPreview(rows.getText(0))) }
        }
    }

    companion object {
        const val FILE_NAME = "agent.db"
        const val SCHEMA_VERSION = 29
        private const val APPLICATION_ID = 0x54485441
        // On POSIX, closing ANY descriptor of a locked file can drop this process's lock.
        // Reject duplicate instances before even opening a second descriptor.
        private val writers = mutableSetOf<Path>()

        /** Called inside the platform helper's onCreate transaction, or our JVM transaction.
         * The platform helper owns its user_version update in that same transaction.
         */
        fun createSchema(connection: SQLiteConnection) {
            connection.verifyWriteConfiguration()
            require(connection.longValue("PRAGMA application_id") == 0L &&
                connection.longValue("SELECT count(*) FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata'") == 0L) {
                "Unrecognized agent database"
            }
            connection.execute("CREATE TABLE invocations (call_id TEXT PRIMARY KEY NOT NULL, revision INTEGER NOT NULL, size INTEGER NOT NULL, hash TEXT NOT NULL)")
            connection.execute("CREATE TABLE record_chunks (call_id TEXT NOT NULL REFERENCES invocations(call_id) ON DELETE CASCADE, ordinal INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(call_id, ordinal)) WITHOUT ROWID")
            connection.execute("CREATE TABLE contents (hash TEXT PRIMARY KEY NOT NULL, size INTEGER NOT NULL)")
            connection.execute("CREATE TABLE content_manifests (hash TEXT NOT NULL REFERENCES contents(hash) ON DELETE CASCADE, ordinal INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(hash, ordinal)) WITHOUT ROWID")
            connection.execute("CREATE TABLE content_chunks (hash TEXT NOT NULL REFERENCES contents(hash) ON DELETE CASCADE, ordinal INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(hash, ordinal)) WITHOUT ROWID")
            connection.execute("CREATE TABLE invocation_contents (call_id TEXT NOT NULL REFERENCES invocations(call_id) ON DELETE CASCADE, hash TEXT NOT NULL, PRIMARY KEY(call_id, hash)) WITHOUT ROWID")
            connection.execute("CREATE INDEX content_owners ON invocation_contents(hash)")
            createHistorySchema(connection)
            createSessionMetadataSchema(connection)
            createCharacterSchema(connection)
            createDeletionSchema(connection)
            createQuarantineSchema(connection)
            createPrivateImageSchema(connection)
            addImageMetadata(connection)
            createRunCatalogSchema(connection)
            createComposerSchema(connection)
            createDocumentBlobSchema(connection)
            createSdkBlobSchema(connection)
            io.github.bytejuno.thetacore.agent.memory.createMemorySchema(connection)
            io.github.bytejuno.thetacore.agent.memory.createMemoryBlockHistorySchema(connection)
            createSharedImportSchema(connection)
            io.github.bytejuno.thetacore.agent.memory.createMemorySuppressionSchema(connection)
            connection.execute("PRAGMA application_id=$APPLICATION_ID")
            connection.execute("PRAGMA user_version=$SCHEMA_VERSION")
        }

        private fun createHistorySchema(connection: SQLiteConnection) {
            connection.execute("CREATE TABLE sessions (session_id TEXT PRIMARY KEY NOT NULL, revision INTEGER NOT NULL CHECK(revision>=0)) WITHOUT ROWID")
            connection.execute("CREATE TABLE history_values (session_id TEXT NOT NULL REFERENCES sessions(session_id), name TEXT NOT NULL, PRIMARY KEY(session_id,name)) WITHOUT ROWID")
            connection.execute("CREATE TABLE history_chunks (session_id TEXT NOT NULL, name TEXT NOT NULL, ordinal INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(session_id,name,ordinal), FOREIGN KEY(session_id,name) REFERENCES history_values(session_id,name) ON DELETE CASCADE) WITHOUT ROWID")
        }
        private fun createDeletionSchema(connection: SQLiteConnection) {
            connection.execute("CREATE TABLE deleted_sessions (session_id TEXT PRIMARY KEY NOT NULL) WITHOUT ROWID")
        }
        private fun createQuarantineSchema(connection: SQLiteConnection) {
            // A missing contents row must still be able to carry a durable quarantine.
            connection.execute("CREATE TABLE quarantined_contents (hash TEXT PRIMARY KEY NOT NULL) WITHOUT ROWID")
        }
        private fun createPrivateImageSchema(connection: SQLiteConnection) {
            connection.execute("CREATE TABLE private_image_attempts (session_id TEXT NOT NULL, call_id TEXT NOT NULL, size INTEGER, hash TEXT, PRIMARY KEY(session_id,call_id)) WITHOUT ROWID")
            connection.execute("CREATE TABLE private_image_chunks (session_id TEXT NOT NULL, call_id TEXT NOT NULL, ordinal INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(session_id,call_id,ordinal), FOREIGN KEY(session_id,call_id) REFERENCES private_image_attempts(session_id,call_id) ON DELETE CASCADE) WITHOUT ROWID")
        }
        private fun createRunCatalogSchema(connection: SQLiteConnection) {
            connection.execute("CREATE TABLE run_catalogs (run_id TEXT PRIMARY KEY NOT NULL, size INTEGER NOT NULL, hash TEXT NOT NULL) WITHOUT ROWID")
            connection.execute("CREATE TABLE run_catalog_chunks (run_id TEXT NOT NULL REFERENCES run_catalogs(run_id) ON DELETE CASCADE, ordinal INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(run_id, ordinal)) WITHOUT ROWID")
        }
        private fun addImageMetadata(connection: SQLiteConnection) {
            val existing = connection.prepare("PRAGMA table_info(private_image_attempts)").use { rows ->
                buildSet { while (rows.step()) add(rows.getText(1)) }
            }
            if ("generated_at" !in existing) connection.execute("ALTER TABLE private_image_attempts ADD COLUMN generated_at INTEGER")
            if ("image_model" !in existing) connection.execute("ALTER TABLE private_image_attempts ADD COLUMN image_model TEXT")
        }

        /** Only recognized SQLite schemas are upgraded; legacy files are never imported. */
        fun upgradeSchema(connection: SQLiteConnection, oldVersion: Int, newVersion: Int) {
            connection.verifyWriteConfiguration()
            require(oldVersion in 1 until SCHEMA_VERSION && newVersion == SCHEMA_VERSION &&
                connection.longValue("PRAGMA application_id") == APPLICATION_ID.toLong())
            if (oldVersion == 1) createHistorySchema(connection)
            if (oldVersion < 3) createDeletionSchema(connection)
            if (oldVersion < 4) createQuarantineSchema(connection)
            if (oldVersion < 5) createPrivateImageSchema(connection)
            if (oldVersion < 6) createRunCatalogSchema(connection)
            if (oldVersion < 7) createComposerSchema(connection)
            if (oldVersion < 8) createDocumentBlobSchema(connection)
            if (oldVersion < 9) io.github.bytejuno.thetacore.agent.memory.createMemorySchema(connection)
            if (oldVersion < 10) createSharedImportSchema(connection)
            if (oldVersion < 13) createSdkBlobSchema(connection)
            if (oldVersion < 15) io.github.bytejuno.thetacore.agent.memory.upgradeMemorySchemaToV15(connection)
            if (oldVersion < 16) addImageMetadata(connection)
            if (oldVersion < 27) io.github.bytejuno.thetacore.agent.memory.createMemorySuppressionSchema(connection)
            if (oldVersion < 29) io.github.bytejuno.thetacore.agent.memory.upgradeMemorySchemaToV29(connection)
            createSessionMetadataSchema(connection)
            createCharacterSchema(connection)
            connection.execute("PRAGMA user_version=$SCHEMA_VERSION")
        }

        private fun Path.toRealPathParent(): Path = parent.toRealPath().resolve(fileName)
        private fun summaryRoot(file: Path) = file.resolveSibling("${file.fileName}.summaries")
        private fun validateSummaryDirectories(file: Path) {
            val root = checkedSessionDirectory(summaryRoot(file), allowMissing = true)
            if (Files.exists(root, NOFOLLOW_LINKS)) Files.newDirectoryStream(root).use { paths ->
                for (path in paths) if (path.fileName.toString().matches(Regex("[0-9a-f]{64}"))) {
                    checkedSessionDirectory(path.resolve("summary-tmp"), allowMissing = true)
                }
            }
        }

        fun open(file: Path, driver: SQLiteDriver): AgentDatabase = openForInitialization(file, driver)

        internal fun openForInitialization(file: Path, driver: SQLiteDriver, fault: (SqliteInitStage) -> Unit = {}): AgentDatabase {
            // Reject raw traversal and links BEFORE canonicalization, lock/provenance creation,
            // SQLite WAL recovery or schema writes. Validate scratch roots without cleaning them.
            val canonical = try {
                require(file.none { it.toString() == "." || it.toString() == ".." })
                val absolute = file.toAbsolutePath()
                checkedSessionDirectory(absolute.parent)
                for (suffix in listOf("", ".writer.lock", "-wal", "-shm", "-journal")) {
                    val path = absolute.resolveSibling("${absolute.fileName}$suffix")
                    require(!Files.exists(path, NOFOLLOW_LINKS) || Files.isRegularFile(path, NOFOLLOW_LINKS))
                }
                validateSummaryDirectories(absolute)
                absolute.toRealPathParent()
            } catch (error: Exception) { throw StoreException("Invalid database or summary path", cause = error) }
            synchronized(writers) {
                if (!writers.add(canonical)) throw StoreException("Agent database already has a writer")
            }
            val channel = try {
                FileChannel.open(canonical.resolveSibling("${canonical.fileName}.writer.lock"), CREATE, READ, WRITE)
            } catch (error: Throwable) {
                synchronized(writers) { writers.remove(canonical) }
                if (error !is Exception) throw error
                throw StoreException("Cannot acquire agent database writer lock", cause = error)
            }
            var lock: FileLock? = null
            var connection: SQLiteConnection? = null
            try {
                lock = channel.tryLock() ?: throw StoreException("Agent database already has a writer")
                val provenance = DatabaseProvenance(canonical, channel)
                provenance.beforeOpen() // Must precede Android helper onConfigure/onCreate.
                fault(SqliteInitStage.AFTER_PROVENANCE)
                connection = driver.open(canonical.toString())
                fault(SqliteInitStage.AFTER_OPEN)
                val version = connection.longValue("PRAGMA user_version")
                require(version in 0..SCHEMA_VERSION.toLong()) { "Unsupported agent database schema $version" }
                if (version == 0L) {
                    require(connection.longValue("PRAGMA application_id") == 0L &&
                        connection.longValue("SELECT count(*) FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'") == 0L) {
                        "Unrecognized agent database"
                    }
                } else require(connection.longValue("PRAGMA application_id") == APPLICATION_ID.toLong()) {
                    "Invalid agent database identity"
                }
                require(connection.textValue("PRAGMA journal_mode=WAL").equals("wal", true)) { "WAL unavailable" }
                // Pooled drivers must configure every connection before open returns (Android's
                // onConfigure uses execPerConnectionSQL). A standalone PRAGMA may hit a reader.
                if (!driver.hasConnectionPool) {
                    connection.execute("PRAGMA synchronous=FULL")
                    connection.execute("PRAGMA foreign_keys=ON")
                }
                connection.execute("BEGIN IMMEDIATE")
                try {
                    connection.verifyWriteConfiguration()
                    if (version == 0L) createSchema(connection)
                    else if (version < SCHEMA_VERSION) upgradeSchema(connection, version.toInt(), SCHEMA_VERSION)
                    fault(SqliteInitStage.BEFORE_SCHEMA_COMMIT)
                    connection.execute("COMMIT")
                    fault(SqliteInitStage.AFTER_SCHEMA_COMMIT)
                } catch (error: Throwable) {
                    runCatching { connection.execute("ROLLBACK") }
                    throw error
                }
                connection.prepare("PRAGMA wal_checkpoint(FULL)").use {
                    require(it.step() && it.getLong(0) == 0L && it.getLong(1) == it.getLong(2)) { "Schema checkpoint incomplete" }
                }
                fault(SqliteInitStage.AFTER_CHECKPOINT)
                provenance.establish()
                fault(SqliteInitStage.AFTER_ESTABLISHED)
                return AgentDatabase(connection, channel, lock, canonical)
            } catch (error: Throwable) {
                runCatching { connection?.close() }
                runCatching { lock?.release() }
                try { runCatching { channel.close() } }
                finally { synchronized(writers) { writers.remove(canonical) } }
                if (error !is Exception) throw error
                throw StoreException("Cannot open agent database: ${error.message}", cause = error)
            }
        }
    }
}

/** Read-only checks while BEGIN IMMEDIATE pins this thread to the actual writer.
 * Never SET synchronous inside a transaction: SQLite rejects it.
 */
internal fun SQLiteConnection.verifyWriteConfiguration() {
    require(inTransaction()) { "Write connection is not pinned" }
    require(textValue("PRAGMA journal_mode").equals("wal", true)) { "Writer WAL unavailable" }
    require(longValue("PRAGMA synchronous") == 2L) { "Writer FULL synchronization unavailable" }
    require(longValue("PRAGMA foreign_keys") == 1L) { "Writer foreign keys unavailable" }
}

internal fun SQLiteConnection.execute(sql: String) { prepare(sql).use { it.step() } }
internal fun SQLiteConnection.longValue(sql: String): Long = prepare(sql).use { check(it.step()); it.getLong(0) }
internal fun SQLiteConnection.textValue(sql: String): String = prepare(sql).use { check(it.step()); it.getText(0) }
