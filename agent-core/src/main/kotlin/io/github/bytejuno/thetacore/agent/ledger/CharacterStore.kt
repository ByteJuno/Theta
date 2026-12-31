package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.SQLiteConnection
import io.github.bytejuno.thetacore.agent.run.HistoryCodec
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

internal fun createCharacterSchema(db: SQLiteConnection) {
    db.execute("""CREATE TABLE IF NOT EXISTS local_characters(
        id TEXT PRIMARY KEY NOT NULL, revision INTEGER NOT NULL, favorite INTEGER NOT NULL,
        updated INTEGER NOT NULL, card TEXT NOT NULL, portrait BLOB
    ) WITHOUT ROWID""")
    db.execute("""CREATE TABLE IF NOT EXISTS character_memory(
        character_id TEXT PRIMARY KEY NOT NULL REFERENCES local_characters(id) ON DELETE CASCADE,
        revision INTEGER NOT NULL, enabled INTEGER NOT NULL, content TEXT NOT NULL
    ) WITHOUT ROWID""")
    // Keep the last card separately so deletion from the library never changes the meaning of a chat.
    db.execute("""CREATE TABLE IF NOT EXISTS character_chats(
        session_id TEXT PRIMARY KEY NOT NULL REFERENCES sessions(session_id) ON DELETE CASCADE,
        character_id TEXT NOT NULL, snapshot TEXT NOT NULL, user_name TEXT NOT NULL,
        user_description TEXT NOT NULL, greeting TEXT NOT NULL, notes TEXT NOT NULL
    ) WITHOUT ROWID""")
    db.execute("CREATE INDEX IF NOT EXISTS character_chat_index ON character_chats(character_id)")
}

@Serializable
data class CharacterLore(val keys: List<String>, val text: String, val always: Boolean = false,
    val sourceIndex: Int? = null, val secondary: List<String> = emptyList(),
    val caseSensitive: Boolean = false, val priority: Int = 0, val order: Int = 0,
    val depth: Int? = null, val before: Boolean = false, val wholeWords: Boolean = false,
    val probability: Int = 100)

@Serializable
data class CharacterCard(
    val name: String,
    val description: String = "",
    val personality: String = "",
    val scenario: String = "",
    val greeting: String = "",
    val examples: String = "",
    val instructions: String = "",
    val alternatives: List<String> = emptyList(),
    val lore: List<CharacterLore> = emptyList(),
    val tags: List<String> = emptyList(),
    val author: String = "",
    val source: String = "",
    val loreDepth: Int = 6,
    val loreBudget: Int? = null,
    val recursive: Boolean = false,
    // A missing probability rule in an older import was opaque, never deleted by the editor.
    val importedProbabilityRules: Boolean = false,
) {
    fun checked(): CharacterCard {
        require(name.isNotBlank() && normalizedSessionTitle(name) == name)
        characterField(name, 64, singleLine = true)
        characterField(description, 24000)
        characterField(personality, 8000)
        characterField(scenario, 16000)
        characterField(greeting, 8000)
        characterField(examples, 16000)
        characterField(instructions, 16000)
        characterField(author, 256, singleLine = true)
        require(alternatives.size <= 32 && tags.size <= 64 && lore.size <= 256)
        alternatives.forEach { characterField(it, 8000) }
        tags.forEach { characterField(it, 128, singleLine = true) }
        require(loreDepth in 0..64 && (loreBudget == null || loreBudget >= 0))
        lore.forEach { entry ->
            require(entry.text.isNotBlank() && entry.keys.size <= 32 && (entry.always || entry.keys.isNotEmpty()))
            require(entry.secondary.size <= 32 && (entry.depth == null || entry.depth in 0..64))
            require(entry.probability in 0..100)
            (entry.keys + entry.secondary).forEach { require(it.isNotBlank()); characterField(it, 128, singleLine = true) }
            characterField(entry.text, 4000)
        }
        require(source.length <= 262144)
        HistoryCodec.requireUtf8(source)
        return this
    }
}

private fun characterField(value: String, limit: Int, singleLine: Boolean = false) {
    require(value.codePointCount(0, value.length) <= limit)
    HistoryCodec.requireUtf8(value)
    require(value.none { it.isISOControl() && (singleLine || it !in "\n\r\t") })
}

data class CharacterMemory(val characterId: String, val revision: Long = 0, val enabled: Boolean = false,
    val content: String = "") {
    fun linesMatching(query: String) = content.lineSequence().mapIndexedNotNull { i, line ->
        if (line.contains(query.trim(), ignoreCase = true)) (i + 1) to line else null
    }.toList()

    fun edited(mode: String, text: String, start: Int? = null, end: Int? = null): String {
        require(enabled && !text.contains('\r'))
        val lines = content.lines()
        val result = when (mode) {
            "clear" -> {
                require(start == null && end == null && text.isEmpty())
                ""
            }
            "append" -> {
                require(start == null && end == null && text.isNotBlank())
                if (content.isBlank()) text else content + "\n" + text
            }
            "replace_range" -> {
                require(start != null && end != null && start in 1..lines.size && end in start..lines.size)
                (lines.take(start - 1) + (if (text.isEmpty()) emptyList() else text.lines()) + lines.drop(end)).joinToString("\n")
            }
            else -> error("Invalid character memory edit")
        }
        return result.also { validate(it) }
    }

    companion object {
        const val LIMIT = 8000
        fun validate(text: String) {
            characterField(text, LIMIT)
            require(text.count { it == '\n' } < 300 && !text.contains('\r'))
        }
    }
}

data class LocalCharacter(val id: String, val revision: Long, val card: CharacterCard, val favorite: Boolean,
    val updated: Long, val hasPortrait: Boolean = false)

data class CharacterChat(val characterId: String, val card: CharacterCard, val userName: String = "",
    val userDescription: String = "", val greeting: String = card.greeting, val notes: String = "") {
    fun checked(): CharacterChat {
        characterField(userName, 64, singleLine = true)
        characterField(userDescription, 2000)
        characterField(greeting, 8000)
        characterField(notes, 8000)
        return this
    }
}

/** All validation happens before beginning a write. The database serializes compare-and-swap updates. */
class CharacterStore internal constructor(private val db: AgentDatabase) {
    private fun encode(card: CharacterCard): String = Json.encodeToString(card.checked()).also {
        require(it.toByteArray().size <= 512 * 1024)
    }
    private fun decode(raw: String) = Json.decodeFromString<CharacterCard>(raw).checked()

    fun list(): List<LocalCharacter> = db.access {
        db.connection.prepare("SELECT id,revision,card,favorite,updated,portrait IS NOT NULL FROM local_characters ORDER BY favorite DESC,updated DESC,id").use { q ->
            buildList { while (q.step()) add(LocalCharacter(q.getText(0), q.getLong(1), decode(q.getText(2)),
                q.getLong(3) != 0L, q.getLong(4), q.getLong(5) != 0L)) }
        }
    }
    fun get(id: String): LocalCharacter? = db.access {
        db.connection.prepare("SELECT revision,card,favorite,updated,portrait IS NOT NULL FROM local_characters WHERE id=?").use { q ->
            q.bindText(1, id)
            if (!q.step()) null else LocalCharacter(id, q.getLong(0), decode(q.getText(1)), q.getLong(2) != 0L,
                q.getLong(3), q.getLong(4) != 0L)
        }
    }
    fun memory(id: String): CharacterMemory? = db.access {
        db.connection.prepare("""SELECT m.revision,m.enabled,m.content FROM local_characters AS c
            LEFT JOIN character_memory AS m ON m.character_id=c.id WHERE c.id=?""").use { q ->
            q.bindText(1, id)
            if (!q.step()) null else if (q.isNull(0)) CharacterMemory(id)
            else CharacterMemory(id, q.getLong(0), q.getLong(1) != 0L, q.getText(2))
        }
    }

    fun saveMemory(expected: CharacterMemory, enabled: Boolean, content: String): CharacterMemory? = db.access {
        CharacterMemory.validate(content)
        if (memory(expected.characterId) != expected) return@access null
        val next = expected.copy(revision = expected.revision + 1, enabled = enabled, content = content)
        db.transaction {
            db.connection.prepare("""INSERT OR REPLACE INTO character_memory(character_id,revision,enabled,content)
                VALUES(?,?,?,?)""").use { q ->
                q.bindText(1, next.characterId); q.bindLong(2, next.revision)
                q.bindLong(3, if (next.enabled) 1L else 0L); q.bindText(4, next.content); q.step()
            }
        }
        next
    }

    fun portrait(id: String): ByteArray? = db.access {
        db.connection.prepare("SELECT portrait FROM local_characters WHERE id=? AND length(portrait) BETWEEN 1 AND 262144").use { q ->
            q.bindText(1, id)
            if (q.step()) q.getBlob(0) else null
        }
    }
    fun save(expected: LocalCharacter?, card: CharacterCard, favorite: Boolean = expected?.favorite ?: false,
        portrait: ByteArray? = null): LocalCharacter? = db.access {
        val raw = encode(card)
        require(portrait == null || portrait.size in 1..262144)
        if (expected != null && get(expected.id)?.revision != expected.revision) return@access null
        val id = expected?.id ?: UUID.randomUUID().toString()
        val next = (expected?.revision ?: 0) + 1
        val now = System.currentTimeMillis()
        val snapshot = if (expected != null && card != expected.card) encode(card.copy(source = "")) else null
        db.transaction {
            db.connection.prepare(if (expected == null)
                "INSERT INTO local_characters(revision,card,favorite,updated,portrait,id) VALUES(?,?,?,?,?,?)"
                else "UPDATE local_characters SET revision=?,card=?,favorite=?,updated=?,portrait=COALESCE(?,portrait) WHERE id=?").use { q ->
                q.bindLong(1, next)
                q.bindText(2, raw)
                q.bindLong(3, if (favorite) 1 else 0)
                q.bindLong(4, now)
                if (portrait == null) q.bindNull(5) else q.bindBlob(5, portrait)
                q.bindText(6, id)
                q.step()
            }
            if (snapshot != null) db.connection.prepare("UPDATE character_chats SET snapshot=? WHERE character_id=?").use {
                it.bindText(1, snapshot); it.bindText(2, id); it.step()
            }
        }
        LocalCharacter(id, next, card, favorite, now, portrait != null || expected?.hasPortrait == true)
    }
    fun delete(expected: LocalCharacter): Boolean = db.access {
        if (get(expected.id)?.revision != expected.revision) return@access false
        db.transaction {
            db.connection.prepare("DELETE FROM local_characters WHERE id=?").use { it.bindText(1, expected.id); it.step() }
        }
        true
    }
    fun forSession(sessionId: String): CharacterChat? = db.access {
        db.connection.prepare("SELECT character_id,snapshot,user_name,user_description,greeting,notes FROM character_chats WHERE session_id=?").use { q ->
            q.bindText(1, sessionId)
            if (!q.step()) null else CharacterChat(q.getText(0), decode(q.getText(1)), q.getText(2),
                q.getText(3), q.getText(4), q.getText(5)).checked()
        }
    }
    fun bindNew(sessionId: String, profile: LocalCharacter, userName: String = "", userDescription: String = "",
        greeting: String = profile.card.greeting): CharacterChat = db.access {
        val current = requireNotNull(get(profile.id))
        require(current.revision == profile.revision)
        val card = current.card.copy(source = "")
        require(greeting == card.greeting || greeting in card.alternatives)
        insert(sessionId, CharacterChat(current.id, card, userName.trim(), userDescription.trim(), greeting))
    }
    fun inherit(sourceId: String, newId: String) = db.access {
        forSession(sourceId)?.let { insert(newId, it) }
    }
    private fun insert(sessionId: String, chat: CharacterChat): CharacterChat {
        chat.checked()
        val snapshot = encode(chat.card)
        require(!db.isSessionDeleted(sessionId) && forSession(sessionId) == null)
        require(sessionId in db.emptyComposers || db.connection.prepare("SELECT 1 FROM sessions WHERE session_id=? AND revision=0").use {
            it.bindText(1, sessionId); it.step()
        })
        db.transaction {
            // Keep the snapshot with its private draft. A greeting is not a submitted turn.
            db.materializeComposerInTransaction(sessionId)
            db.connection.prepare("INSERT INTO character_chats(session_id,character_id,snapshot,user_name,user_description,greeting,notes) VALUES(?,?,?,?,?,?,?)").use { q ->
                listOf(sessionId, chat.characterId, snapshot, chat.userName, chat.userDescription, chat.greeting, chat.notes)
                    .forEachIndexed { index, value -> q.bindText(index + 1, value) }
                q.step()
            }
        }
        return chat
    }
    fun updateStory(sessionId: String, expected: CharacterChat, userName: String, userDescription: String, notes: String): Boolean = db.access {
        val next = expected.copy(userName = userName.trim(), userDescription = userDescription.trim(), notes = notes.trim()).checked()
        if (forSession(sessionId) != expected) return@access false
        db.transaction {
            db.connection.prepare("UPDATE character_chats SET user_name=?,user_description=?,notes=? WHERE session_id=?").use {
                it.bindText(1, next.userName); it.bindText(2, next.userDescription); it.bindText(3, next.notes)
                it.bindText(4, sessionId); it.step()
            }
        }
        true
    }
}
