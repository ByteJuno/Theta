package io.github.bytejuno.thetacore.agent.ledger

import io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits
import io.github.bytejuno.thetacore.agent.run.ChatModelRoute
import kotlinx.serialization.json.Json
import java.util.UUID

const val MAX_COMPOSER_FOLLOW_UPS = 8

/** Only lightweight metadata travels through Compose and inactive session caches. */
data class ComposerFollowUp(val id: String, val text: String, val images: Int = 0, val documents: Int = 0,
    val modelRoute: ChatModelRoute? = null) {
    val attachments get() = images + documents
    internal val imageKind get() = "queued-image-$id"
    internal val documentKind get() = "queued-document-$id"
}

/** Queue, draft and history live in the same SQLite database. The original draft receipts
 * retire when moved, and queue receipts retire with the corresponding history admission. */
class ComposerQueue internal constructor(private val database: AgentDatabase, private val drafts: SessionComposerStore) {
    private val db get() = database.connection

    fun list(session: String): List<ComposerFollowUp> = database.access {
        db.prepare("""SELECT q.id,q.value,
            (SELECT count(*) FROM composer_parts p WHERE p.session_id=q.session_id AND p.kind='queued-image-'||q.id),
            (SELECT count(*) FROM composer_parts p WHERE p.session_id=q.session_id AND p.kind='queued-document-'||q.id),
            (SELECT value FROM composer_parts p WHERE p.session_id=q.session_id AND p.kind='queued-model' AND p.id=q.id)
            FROM composer_parts q WHERE session_id=? AND kind='followup' ORDER BY position,id""").use { rows ->
            rows.bindText(1, session)
            buildList {
                while (rows.step()) add(ComposerFollowUp(rows.getText(0), rows.getText(1),
                    rows.getLong(2).toInt(), rows.getLong(3).toInt(),
                    if (rows.isNull(4)) null else Json.decodeFromString<ChatModelRoute>(rows.getText(4))))
            }
        }
    }

    fun readHead(session: String, expected: ComposerFollowUp): ComposerSnapshot? = database.access {
        if (list(session).firstOrNull() != expected) return@access null
        drafts.readParts(session, expected).also {
            check(it.images.size == expected.images && it.documents.size == expected.documents)
        }
    }

    private fun current(session: String, expected: List<ComposerFollowUp>): Boolean =
        !database.isSessionDeleted(session) && db.prepare("SELECT 1 FROM sessions WHERE session_id=?").use {
            it.bindText(1, session)
            it.step()
        } && list(session) == expected

    /** Reordering and editing never copy or re-encode an attachment. */
    fun replace(session: String, expected: List<ComposerFollowUp>, next: List<ComposerFollowUp>): Boolean {
        if (next.size > MAX_COMPOSER_FOLLOW_UPS || next.distinctBy { it.id }.size != next.size) return false
        val original = expected.associateBy { it.id }
        if (next.any { row ->
                val old = original[row.id]
                row.id.length !in 1..80 || row.id.isBlank() || row.text.length > 32_000 ||
                    (row.text.isBlank() && row.attachments == 0) || row.images != (old?.images ?: 0) ||
                    row.documents != (old?.documents ?: 0) || (old != null && row.modelRoute != old.modelRoute)
            }) return false
        return database.transaction {
            if (!current(session, expected)) return@transaction false
            if (next.any { it.id !in original && textExists(session, it.id) }) return@transaction false
            val retained = next.map { it.id }.toSet()
            for (removed in expected) if (removed.id !in retained) retire(session, removed.id)
            next.forEachIndexed { position, item -> put(session, item, position) }
            true
        }
    }

    /** The UI checkpoints the draft first. Reject stale snapshots without touching either side. */
    fun moveDraft(session: String, expected: List<ComposerFollowUp>, version: String, text: String,
        images: List<String>, documents: List<String>, first: Boolean, modelRoute: ChatModelRoute? = null,
        priorityPrefix: Int = 0): List<ComposerFollowUp>? {
        if (priorityPrefix !in 0..expected.size || expected.size >= MAX_COMPOSER_FOLLOW_UPS || text.length > 32_000 ||
            text.isBlank() && images.isEmpty() && documents.isEmpty()) return null
        return database.transaction {
            if (!current(session, expected) || !matchesDraft(session, version, text, images, documents)) return@transaction null
            val item = ComposerFollowUp(UUID.randomUUID().toString(), text, images.size, documents.size, modelRoute)
            copyParts(session, "image", item.imageKind, 0)
            copyParts(session, "document", item.documentKind, 0)
            drafts.consumeInTransaction(session, ComposerConsumption(setOf(version), images.toSet(), documentIds = documents.toSet()))
            val next = expected.toMutableList().apply { add(if (first) priorityPrefix else size, item) }
            next.forEachIndexed { index, row -> put(session, row, index) }
            next
        }
    }

    /** Recall merges into the existing draft. Never truncate text or drop an attachment to make it fit. */
    fun recall(session: String, expected: List<ComposerFollowUp>, item: ComposerFollowUp, version: String,
        text: String, images: List<String>, documents: List<String>): Boolean {
        val merged = listOf(text, item.text).filter { it.isNotBlank() }.joinToString("\n")
        if (item !in expected || merged.length > 32_000 || images.size + item.images > ImageLimits.PER_MESSAGE ||
            documents.size + item.documents > DocumentLimits.PER_MESSAGE) return false
        return database.transaction {
            if (!current(session, expected) || !matchesDraft(session, version, text, images, documents)) return@transaction false
            val newVersion = UUID.randomUUID().toString()
            drafts.consumeInTransaction(session, ComposerConsumption(setOf(version), emptySet()))
            db.prepare("INSERT INTO composer_parts VALUES(?,'text',?,0,?)").use {
                it.bindText(1, session)
                it.bindText(2, newVersion)
                it.bindText(3, merged)
                it.step()
            }
            copyParts(session, item.imageKind, "image", images.size)
            copyParts(session, item.documentKind, "document", documents.size)
            retire(session, item.id)
            true
        }
    }

    private fun matchesDraft(session: String, version: String, text: String, images: List<String>, documents: List<String>): Boolean {
        if (session to version in database.composerSubmissions) return false
        val live = mutableMapOf<String, MutableList<String>>()
        db.prepare("""SELECT kind,id,value FROM composer_parts WHERE session_id=? AND kind IN ('text','image','document')
            AND value IS NOT NULL ORDER BY position,id""").use { rows ->
            rows.bindText(1, session)
            while (rows.step()) {
                val kind = rows.getText(0)
                if (kind == "text" && text != rows.getText(2)) return false
                live.getOrPut(kind) { mutableListOf() }.add(rows.getText(1))
            }
        }
        val versions = live["text"].orEmpty()
        return (versions == listOf(version) || versions.isEmpty() && text.isEmpty() && !textExists(session, version)) &&
            live["image"].orEmpty() == images && live["document"].orEmpty() == documents
    }

    private fun textExists(session: String, id: String) = db.prepare(
        "SELECT 1 FROM composer_parts WHERE session_id=? AND kind='text' AND id=?").use {
        it.bindText(1, session)
        it.bindText(2, id)
        it.step()
    }

    /** Assign fresh IDs in the destination so a delayed acknowledgment cannot clear a recalled attachment. */
    private fun copyParts(session: String, source: String, target: String, offset: Int) {
        val ids = db.prepare("SELECT id FROM composer_parts WHERE session_id=? AND kind=? AND value IS NOT NULL ORDER BY position,id").use { rows ->
            rows.bindText(1, session)
            rows.bindText(2, source)
            buildList { while (rows.step()) add(rows.getText(0)) }
        }
        ids.forEachIndexed { index, id ->
            val fresh = UUID.randomUUID().toString()
            db.prepare("""INSERT INTO composer_parts SELECT session_id,?,?,?,value FROM composer_parts
                WHERE session_id=? AND kind=? AND id=?""").use {
                it.bindText(1, target)
                it.bindText(2, fresh)
                it.bindLong(3, (offset + index).toLong())
                it.bindText(4, session)
                it.bindText(5, source)
                it.bindText(6, id)
                it.step()
            }
            db.prepare("""INSERT INTO composer_chunks SELECT session_id,?,?,ordinal,bytes FROM composer_chunks
                WHERE session_id=? AND kind=? AND id=?""").use {
                it.bindText(1, target)
                it.bindText(2, fresh)
                it.bindText(3, session)
                it.bindText(4, source)
                it.bindText(5, id)
                it.step()
            }
        }
    }

    private fun put(session: String, row: ComposerFollowUp, index: Int) {
        if (row.modelRoute != null) db.prepare("INSERT OR IGNORE INTO composer_parts VALUES(?,'queued-model',?,0,?)").use {
            it.bindText(1, session)
            it.bindText(2, row.id)
            it.bindText(3, Json.encodeToString(row.modelRoute))
            it.step()
        }
        db.prepare("INSERT OR REPLACE INTO composer_parts VALUES(?,'followup',?,?,?)").use {
            it.bindText(1, session)
            it.bindText(2, row.id)
            it.bindLong(3, index.toLong())
            it.bindText(4, row.text)
            it.step()
        }
    }

    private fun retire(session: String, id: String) {
        drafts.consumeInTransaction(session, ComposerConsumption(setOf(id), emptySet()))
    }

    internal fun removeInTransaction(session: String, id: String) {
        db.prepare("""DELETE FROM composer_parts WHERE session_id=?
            AND ((kind IN ('followup','queued-model') AND id=?) OR kind IN (?,?))""").use {
            it.bindText(1, session)
            it.bindText(2, id)
            it.bindText(3, "queued-image-$id")
            it.bindText(4, "queued-document-$id")
            it.step()
        }
    }
}
