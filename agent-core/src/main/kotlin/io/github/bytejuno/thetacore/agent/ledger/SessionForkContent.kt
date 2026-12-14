package io.github.bytejuno.thetacore.agent.ledger

import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Message

/** Trusted host-only import of content already owned by the selected replay prefix.
 * Adds independent content roots, never copies invocation authority or edits source records. */
class SessionForkContent(private val database: AgentDatabase) {
    fun copy(source: String, target: String, messages: List<Message>, records: List<InvocationRecord>,
        documentIds: Set<String>): Unit = database.access {
        require(source != target && !database.isSessionDeleted(source) && !database.isSessionDeleted(target))
        val db = database.connection
        require(db.prepare("SELECT revision FROM sessions WHERE session_id=?").use {
            it.bindText(1, target); it.step() && it.getLong(0) == 0L
        })
        val calls = messages.flatMap { it.parts.filterIsInstance<ContentPart.ToolCall>() }.map { it.binding.callId }.toSet()
        val copiedRecords = records.filter { it.callId in calls }
        // Previously forked calls retain their original immutable ledger identity. Their bytes
        // must already be readable through roots in the source fork, not the original session.
        require(copiedRecords.map { it.callId }.toSet() == calls)
        val refs = copiedRecords.flatMap { it.blobReferences() }.distinct()
        val images = messages.flatMap { it.parts.filterIsInstance<ContentPart.Media>() }.map { "user-image:${it.blob.id}" }.toSet() + calls
        for (ref in refs) {
            val owned = db.prepare("""SELECT 1 FROM document_blobs WHERE session_id=? AND id=? AND hash=?
                UNION ALL SELECT 1 FROM invocation_contents c JOIN invocations i ON i.call_id=c.call_id
                WHERE i.call_id=? AND c.hash=? LIMIT 1""").use {
                it.bindText(1, source); it.bindText(2, ref.id); it.bindText(3, ref.contentHash)
                val original = copiedRecords.first { record -> ref in record.blobReferences() }
                it.bindText(4, original.callId.takeIf { _ -> original.input.sessionId == source }.orEmpty())
                it.bindText(5, ref.contentHash); it.step()
            }
            require(owned) { "Fork content is not owned by source history" }
        }
        for (id in documentIds) require(db.prepare("SELECT 1 FROM document_blobs WHERE session_id=? AND id=?").use {
            it.bindText(1, source); it.bindText(2, id); it.step()
        }) { "Document content unavailable" }
        for (key in images.filter { it.startsWith("user-image:") }) require(db.prepare(
            "SELECT 1 FROM private_image_attempts WHERE session_id=? AND call_id=? AND size IS NOT NULL").use {
            it.bindText(1, source); it.bindText(2, key); it.step()
        }) { "Image content unavailable" }
        database.transaction {
            for (ref in refs) {
                // Quarantined references retain quarantine; importing never makes damage readable.
                db.prepare("INSERT OR IGNORE INTO document_blobs VALUES(?,?,?,?,?,?)").use {
                    it.bindText(1, target); it.bindText(2, ref.id); it.bindText(3, ref.contentHash)
                    it.bindText(4, ref.mimeType); it.bindLong(5, ref.sizeBytes)
                    it.bindText(6, ref.chunksHash.orEmpty()); it.step()
                }
            }
            for (id in documentIds) {
                db.prepare("INSERT OR IGNORE INTO document_blobs SELECT ?,id,hash,mime,size,chunks_hash FROM document_blobs WHERE session_id=? AND id=?").use {
                    it.bindText(1, target); it.bindText(2, source); it.bindText(3, id); it.step()
                }
            }
            for (key in images) {
                db.prepare("""INSERT OR IGNORE INTO private_image_attempts(session_id,call_id,size,hash,generated_at,image_model)
                    SELECT ?,call_id,size,hash,generated_at,image_model FROM private_image_attempts WHERE session_id=? AND call_id=?""").use {
                    it.bindText(1, target); it.bindText(2, source); it.bindText(3, key); it.step()
                }
                db.prepare("INSERT OR IGNORE INTO private_image_chunks SELECT ?,call_id,ordinal,bytes FROM private_image_chunks WHERE session_id=? AND call_id=?").use {
                    it.bindText(1, target); it.bindText(2, source); it.bindText(3, key); it.step()
                }
            }
        }
    }
}
