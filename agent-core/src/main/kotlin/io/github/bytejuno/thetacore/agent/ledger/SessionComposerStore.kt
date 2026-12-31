package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.SQLiteConnection
import io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.*

internal fun createComposerSchema(db: SQLiteConnection) {
    db.execute("""CREATE TABLE composer_parts (
        session_id TEXT NOT NULL REFERENCES sessions(session_id) ON DELETE CASCADE,
        kind TEXT NOT NULL, id TEXT NOT NULL, position INTEGER NOT NULL, value TEXT,
        PRIMARY KEY(session_id,kind,id)) WITHOUT ROWID""")
    db.execute("""CREATE TABLE composer_chunks (
        session_id TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, ordinal INTEGER NOT NULL,
        bytes BLOB NOT NULL, PRIMARY KEY(session_id,kind,id,ordinal),
        FOREIGN KEY(session_id,kind,id) REFERENCES composer_parts(session_id,kind,id) ON DELETE CASCADE
        ) WITHOUT ROWID""")
}

class ComposerImage(val id: String, val mime: String, val bytes: ByteArray)
class ComposerSnapshot(val version: String?, val text: String, val images: List<ComposerImage>, val documents: List<ComposerDocument> = emptyList())
class ComposerConsumption(
    val versions: Set<String>,
    val imageIds: Set<String>,
    val submittedVersions: Set<String> = versions,
    val submittedImageIds: Set<String> = imageIds,
    val documentIds: Set<String> = emptySet(),
    val submittedDocumentIds: Set<String> = documentIds,
)

class SessionComposerStore(private val database: AgentDatabase) {
    private val db get() = database.connection

    val queue = ComposerQueue(database, this)
    fun followUps(session: String) = queue.list(session)
    fun replaceFollowUps(session: String, expected: List<ComposerFollowUp>, next: List<ComposerFollowUp>) =
        queue.replace(session, expected, next)

    /** Identity-only reservation while a send validates its snapshot. No database lock or
     * content is retained across provider work; cancellation/failure releases the reservation. */
    fun reserveSubmission(session: String, receipt: ComposerConsumption): java.io.Closeable = database.access {
        val keys = receipt.submittedVersions.map { session to it }
        keys.forEach { database.composerSubmissions[it] = (database.composerSubmissions[it] ?: 0) + 1 }
        var released = false
        java.io.Closeable {
            database.access {
                if (!released) {
                    released = true
                    keys.forEach { key ->
                        val remaining = database.composerSubmissions.getValue(key) - 1
                        if (remaining == 0) database.composerSubmissions.remove(key)
                        else database.composerSubmissions[key] = remaining
                    }
                }
            }
        }
    }

    /** Does not touch SQLite. A pending picker can keep the ID alive without a cached editor. */
    fun isTransientComposer(session: String): Boolean = synchronized(database) {
        // A final UI detach can run just after the store closes. Only inspect the in-memory map.
        session in database.emptyComposers
    }

    fun read(session: String): ComposerSnapshot = database.access {
        // Older checkpoints could merge several pages beyond the send limit.
        val overflow = """SELECT id FROM composer_parts WHERE session_id=? AND kind='image'
            AND value IS NOT NULL ORDER BY position,id LIMIT -1 OFFSET ${ImageLimits.PER_MESSAGE}"""
        if (db.prepare(overflow).use { it.bindText(1, session); it.step() }) {
            database.transaction {
                db.prepare("DELETE FROM composer_parts WHERE session_id=? AND kind='image' AND id IN ($overflow)").use {
                    it.bindText(1, session)
                    it.bindText(2, session)
                    it.step()
                }
            }
        }
        readParts(session)
    }

    internal fun readParts(session: String, queued: ComposerFollowUp? = null): ComposerSnapshot {
        val imageKind = queued?.imageKind ?: "image"
        val documentKind = queued?.documentKind ?: "document"
        var version: String? = queued?.id
        var text = queued?.text.orEmpty()
        val images = mutableListOf<ComposerImage>()
        val documents = mutableListOf<ComposerDocument>()
        db.prepare("""SELECT kind,id,value FROM composer_parts WHERE session_id=? AND value IS NOT NULL
            AND kind IN (?,?,?) ORDER BY position,id""").use { rows ->
            rows.bindText(1, session)
            rows.bindText(2, if (queued == null) "text" else "")
            rows.bindText(3, imageKind)
            rows.bindText(4, documentKind)
            while (rows.step()) {
                val id = rows.getText(1)
                if (rows.getText(0) == "text") {
                    version = id
                    text = rows.getText(2)
                } else if (rows.getText(0) == documentKind) {
                    if (documents.size < DocumentLimits.PER_MESSAGE) documents += readDocument(session, id, rows.getText(2), documentKind)
                } else if (rows.getText(0) == imageKind) {
                    val bytes = ByteArrayOutputStream()
                    db.prepare("SELECT bytes FROM composer_chunks WHERE session_id=? AND kind=? AND id=? ORDER BY ordinal").use { chunks ->
                        chunks.bindText(1, session)
                        chunks.bindText(2, imageKind)
                        chunks.bindText(3, id)
                        while (chunks.step()) {
                            val chunk = chunks.getBlob(0)
                            check(chunk.size in 1..CHUNK_SIZE && bytes.size() <= ImageLimits.BYTES - chunk.size)
                            bytes.write(chunk)
                        }
                    }
                    images += ComposerImage(id, rows.getText(2), bytes.toByteArray())
                }
            }
        }
        return ComposerSnapshot(version, text, images, documents)
    }

    fun save(session: String, draft: ComposerSnapshot, previousImages: List<String>, textChanged: Boolean = true, previousDocuments: List<String> = emptyList()): Unit = database.transaction {
        saveInTransaction(session, draft, previousImages, textChanged, previousDocuments)
        Unit
    }

    /** A request identity is generated by the receiving Activity, never from shared content.
     * Keep the receipt in the same transaction as the unsent draft, including its chunks. */
    fun saveSharedImport(session: String, requestId: String, draft: ComposerSnapshot,
        previousImages: List<String>, previousDocuments: List<String>, sourceTextVersion: String): Boolean = database.access {
        require(requestId.isNotBlank())
        if (sharedImportSession(requestId) != null) return@access false
        // Validate the full merge under the database monitor before starting a write. Capacity
        // rejection is a normal input failure, not an uncertain database requiring recovery.
        require(draft.text.length <= 32_000)
        require(draft.images.size <= ImageLimits.PER_MESSAGE && draft.documents.size <= DocumentLimits.PER_MESSAGE)
        require(attachmentOrder(session, "image", draft.images.map { it.id }, previousImages).size <= ImageLimits.PER_MESSAGE)
        require(attachmentOrder(session, "document", draft.documents.map { it.id }, previousDocuments).size <= DocumentLimits.PER_MESSAGE)
        database.transaction {
            // Sending can consume the source while provider IO or UI receipt delivery is pending.
            // Check its original identity under the same database lock as the replacement and
            // receipt write; a fresh merged version must never revive consumed text.
            if (consumed(session, "text", sourceTextVersion) ||
                (session to sourceTextVersion) in database.composerSubmissions) return@transaction false
            if (!saveInTransaction(session, draft, previousImages, true, previousDocuments)) return@transaction false
            // Retire the replaced identity too: a send may have captured it before the share,
            // but not reached admission yet. It must not send a stale prefix of this new draft.
            if (sourceTextVersion != draft.version) put(session, "text", sourceTextVersion, 0, null)
            db.prepare("INSERT INTO shared_import_receipts(request_id,session_id) VALUES(?,?)").use {
                it.bindText(1, requestId); it.bindText(2, session); it.step()
            }
            true
        }
    }

    fun sharedImportSession(requestId: String): String? = database.access {
        db.prepare("SELECT session_id FROM shared_import_receipts WHERE request_id=?").use {
            it.bindText(1, requestId)
            if (it.step()) it.getText(0) else null
        }
    }

    private fun attachmentOrder(session: String, kind: String, selected: Collection<String>, previous: List<String>): List<String> {
        val stored = db.prepare("""SELECT id FROM composer_parts WHERE session_id=?
            AND kind=? AND value IS NOT NULL ORDER BY position,id""").use { rows ->
            rows.bindText(1, session); rows.bindText(2, kind)
            buildList { while (rows.step()) add(rows.getText(0)) }
        }
        val live = selected.distinct().filter { it in stored || (it !in previous && !consumed(session, kind, it)) }
        return live + (stored - previous.toSet() - selected.toSet())
    }

    private fun saveInTransaction(session: String, draft: ComposerSnapshot, previousImages: List<String>,
        textChanged: Boolean, previousDocuments: List<String>): Boolean {
        // Only host-created, still-live drafts can acquire backing storage here.
        if (database.isSessionDeleted(session)) return false
        if (session in database.emptyComposers && draft.text.isEmpty() && draft.images.isEmpty() && draft.documents.isEmpty()) return false
        database.materializeComposerInTransaction(session)
        db.prepare("SELECT 1 FROM sessions WHERE session_id=?").use {
            it.bindText(1, session)
            if (!it.step()) return false
        }
        val version = requireNotNull(draft.version)
        if (textChanged && !consumed(session, "text", version)) {
            db.prepare("DELETE FROM composer_parts WHERE session_id=? AND kind='text' AND value IS NOT NULL").use {
                it.bindText(1, session)
                it.step()
            }
            put(session, "text", version, 0, draft.text)
        } else if (!textChanged && draft.text.isEmpty() && !consumed(session, "text", version)) {
            // An image-only draft still needs a stable initial receipt identity.
            db.prepare("""INSERT INTO composer_parts SELECT ?, 'text', ?, 0, ''
                WHERE NOT EXISTS (SELECT 1 FROM composer_parts WHERE session_id=? AND kind='text' AND value IS NOT NULL)""").use {
                it.bindText(1, session)
                it.bindText(2, version)
                it.bindText(3, session)
                it.step()
            }
        }
        if (draft.images.map { it.id } != previousImages) saveImages(session, draft.images, previousImages)
        if (draft.documents.map { it.id } != previousDocuments) saveDocuments(session, draft.documents, previousDocuments)
        return true
    }

    private fun saveImages(session: String, images: List<ComposerImage>, previous: List<String>) {
        val stored = db.prepare("""SELECT id FROM composer_parts WHERE session_id=?
            AND kind='image' AND value IS NOT NULL ORDER BY position,id""").use { rows ->
            rows.bindText(1, session)
            buildList { while (rows.step()) add(rows.getText(0)) }
        }
        val selected = images.associateBy { it.id }
        // Keep this edit in picker order, then other pages' live additions in storage order.
        // Unchanged ids removed or consumed by another page must stay removed.
        val live = selected.keys.filter { it in stored || (it !in previous && !consumed(session, "image", it)) }
        val order = (live + (stored - previous.toSet() - selected.keys)).take(ImageLimits.PER_MESSAGE)
        for (removed in stored - order.toSet()) {
            db.prepare("DELETE FROM composer_parts WHERE session_id=? AND kind='image' AND id=? AND value IS NOT NULL").use {
                it.bindText(1, session)
                it.bindText(2, removed)
                it.step()
            }
        }
        order.forEachIndexed { position, id ->
            if (id in stored) {
                db.prepare("UPDATE composer_parts SET position=? WHERE session_id=? AND kind='image' AND id=? AND value IS NOT NULL").use {
                    it.bindLong(1, position.toLong())
                    it.bindText(2, session)
                    it.bindText(3, id)
                    it.step()
                }
            } else {
                val image = selected.getValue(id)
                require(image.bytes.size in 1..ImageLimits.BYTES)
                put(session, "image", image.id, position, image.mime)
                db.prepare("INSERT INTO composer_chunks VALUES(?,'image',?,?,?)").use { chunks ->
                    for (offset in image.bytes.indices step CHUNK_SIZE) {
                        chunks.bindText(1, session)
                        chunks.bindText(2, image.id)
                        chunks.bindLong(3, (offset / CHUNK_SIZE).toLong())
                        chunks.bindBlob(4, image.bytes.copyOfRange(offset, minOf(offset + CHUNK_SIZE, image.bytes.size)))
                        chunks.step()
                        chunks.reset()
                    }
                }
            }
        }
    }

    private fun saveDocuments(session: String, documents: List<ComposerDocument>, previous: List<String>) {
        val stored = db.prepare("""SELECT id FROM composer_parts WHERE session_id=?
            AND kind='document' AND value IS NOT NULL ORDER BY position,id""").use { rows ->
            rows.bindText(1, session)
            buildList { while (rows.step()) add(rows.getText(0)) }
        }
        val selected = documents.associateBy { it.id }
        // Keep this edit in picker order, then other pages' live additions in storage order.
        // Unchanged ids removed or consumed by another page must stay removed.
        val live = selected.keys.filter { it in stored || (it !in previous && !consumed(session, "document", it)) }
        val order = (live + (stored - previous.toSet() - selected.keys)).take(DocumentLimits.PER_MESSAGE)
        for (removed in stored - order.toSet()) {
            db.prepare("DELETE FROM composer_parts WHERE session_id=? AND kind='document' AND id=? AND value IS NOT NULL").use {
                it.bindText(1, session)
                it.bindText(2, removed)
                it.step()
            }
        }
        order.forEachIndexed { position, id ->
            if (id in stored) {
                db.prepare("UPDATE composer_parts SET position=? WHERE session_id=? AND kind='document' AND id=? AND value IS NOT NULL").use {
                    it.bindLong(1, position.toLong())
                    it.bindText(2, session)
                    it.bindText(3, id)
                    it.step()
                }
            } else {
                val doc = selected.getValue(id)
                require(doc.text.isNotBlank() && doc.text.length <= DocumentLimits.CHARACTERS)
                require(doc.name.length in 1..160 && doc.mime.length in 1..128 && doc.size in 1..DocumentLimits.BYTES)
                val bytes = doc.text.toByteArray(Charsets.UTF_8)
                val metadata = buildJsonObject { put("name", doc.name); put("mime", doc.mime); put("size", doc.size) }.toString()
                put(session, "document", doc.id, position, metadata)
                db.prepare("INSERT INTO composer_chunks VALUES(?,'document',?,?,?)").use { chunks ->
                    for (offset in bytes.indices step CHUNK_SIZE) {
                        chunks.bindText(1, session)
                        chunks.bindText(2, doc.id)
                        chunks.bindLong(3, (offset / CHUNK_SIZE).toLong())
                        chunks.bindBlob(4, bytes.copyOfRange(offset, minOf(offset + CHUNK_SIZE, bytes.size)))
                        chunks.step()
                        chunks.reset()
                    }
                }
            }
        }
    }

    private fun readDocument(session: String, id: String, metadata: String, kind: String): ComposerDocument {
        val value = Json.parseToJsonElement(metadata).jsonObject
        val output = ByteArrayOutputStream()
        db.prepare("SELECT bytes FROM composer_chunks WHERE session_id=? AND kind=? AND id=? ORDER BY ordinal").use {
            it.bindText(1, session); it.bindText(2, kind); it.bindText(3, id)
            while (it.step()) {
                val bytes = it.getBlob(0)
                check(bytes.size in 1..CHUNK_SIZE && output.size() <= DocumentLimits.CHARACTERS * 4 - bytes.size)
                output.write(bytes)
            }
        }
        return ComposerDocument(id, value.getValue("name").jsonPrimitive.content, value.getValue("mime").jsonPrimitive.content,
            value.getValue("size").jsonPrimitive.long, output.toString(Charsets.UTF_8.name()))
    }

    fun isSessionDeleted(session: String): Boolean = database.access {
        database.isSessionDeleted(session)
    }

    fun deletedSessions(sessionIds: Collection<String>): Set<String> = database.access {
        sessionIds.filter { database.isSessionDeleted(it) }.toSet()
    }

    fun consumed(session: String, version: String?, imageIds: Collection<String>, documentIds: Collection<String> = emptyList()): ComposerConsumption = database.access {
        val versions = if (version != null && consumed(session, "text", version)) setOf(version) else emptySet()
        val images = imageIds.filter { consumed(session, "image", it) }.toSet()
        ComposerConsumption(versions, images, documentIds = documentIds.filter { consumed(session, "document", it) }.toSet())
    }

    fun isSubmittedConsumed(session: String, receipt: ComposerConsumption): Boolean = database.access {
        receipt.submittedVersions.any { consumed(session, "text", it) } ||
            receipt.submittedImageIds.any { consumed(session, "image", it) } ||
            receipt.submittedDocumentIds.any { consumed(session, "document", it) }
    }

    private fun consumed(session: String, kind: String, id: String): Boolean =
        db.prepare("SELECT 1 FROM composer_parts WHERE session_id=? AND kind=? AND id=? AND value IS NULL").use {
            it.bindText(1, session)
            it.bindText(2, kind)
            it.bindText(3, id)
            it.step()
        }

    // Replacing an image row cascades to its chunks. A NULL value retains just the receipt identity.
    private fun put(session: String, kind: String, id: String, position: Int, value: String?) {
        db.prepare("INSERT OR REPLACE INTO composer_parts(session_id,kind,id,position,value) VALUES(?,?,?,?,?)").use {
            it.bindText(1, session)
            it.bindText(2, kind)
            it.bindText(3, id)
            it.bindLong(4, position.toLong())
            if (value == null) it.bindNull(5) else it.bindText(5, value)
            it.step()
        }
    }

    internal fun consumeInTransaction(session: String, receipt: ComposerConsumption) {
        check(db.inTransaction())
        for (version in receipt.versions) {
            put(session, "text", version, 0, null)
            // Remove the matching pending text in the same commit as history admission.
            queue.removeInTransaction(session, version)
        }
        for (id in receipt.imageIds) put(session, "image", id, 0, null)
        for (id in receipt.documentIds) put(session, "document", id, 0, null)
    }

    private companion object {
        const val CHUNK_SIZE = 64 * 1024
    }
}
