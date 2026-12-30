package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import org.junit.Test
import java.nio.file.Files
import kotlin.test.*

class CharacterStoreTest {
    private fun path() = Files.createTempDirectory("character-library").resolve(AgentDatabase.FILE_NAME)

    @Test fun memoryIsOptInAndScopedToCardAcrossStoriesAndSurvivesRestart() {
        val file = path()
        val id = AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val characters = SessionMetadataStore(db).characters
            val card = assertNotNull(characters.save(null, CharacterCard("A")))
            val twin = assertNotNull(characters.save(null, card.card))
            for (key in listOf("one", "two")) {
                SqliteRunHistory.create(db, key).close()
                characters.bindNew(key, card)
            }
            db.transaction {
                db.connection.execute("DROP TABLE character_memory")
                db.connection.execute("PRAGMA user_version=23")
            }
            card.id to twin.id
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val library = SessionMetadataStore(db).characters
            val initial = assertNotNull(library.memory(id.first))
            assertFalse(initial.enabled)
            val saved = assertNotNull(library.saveMemory(initial, true, "First\nDock\nIsland"))
            assertNull(library.saveMemory(initial, true, "stale"))
            assertEquals("First\nRiver\nIsland", saved.edited("replace_range", "River", 2, 2))
            assertEquals("First\nIsland", saved.edited("replace_range", "", 2, 2))
            assertEquals("First\nDock\nIsland\nGuide", saved.edited("append", "Guide"))
            assertEquals(listOf(2 to "Dock"), saved.linesMatching("dOCk"))
            assertEquals("", saved.edited("clear", ""))
            assertFails { saved.edited("clear", "ignored") }
            assertFails { saved.edited("clear", "", 1, 3) }
            assertFails { initial.edited("clear", "") }
            assertFails { saved.edited("replace_range", "bad", 2, 4) }
            assertFails { saved.edited("append", "a".repeat(8001)) }
            assertFails { saved.edited("append", "\na".repeat(300)) }
            assertFails { initial.edited("append", "disabled") }
            assertEquals(CharacterMemory(id.second), library.memory(id.second))
            for (key in listOf("one", "two")) {
                val story = assertNotNull(library.forSession(key))
                assertEquals(saved, library.memory(story.characterId))
                assertEquals("", story.notes)
            }
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val library = SessionMetadataStore(db).characters
            val saved = assertNotNull(library.memory(id.first))
            assertEquals("First\nDock\nIsland", saved.content)
            assertTrue(library.delete(assertNotNull(library.get(id.first))))
            assertNotNull(library.forSession("one"))
            assertNull(library.memory(id.first))
            assertNull(library.saveMemory(saved, true, "stale"))
            assertEquals(0L, db.connection.longValue("SELECT count(*) FROM character_memory"))
        }
    }

    @Test fun migrationKeepsExistingProjectsAndCreatesEmptyLibrary() {
        val file = path()
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "old").close()
            val metadata = SessionMetadataStore(db)
            metadata.createGroup("项目", "old")
            db.transaction {
                db.connection.execute("DROP TABLE character_chats")
                db.connection.execute("DROP TABLE local_characters")
                db.connection.execute("PRAGMA user_version=18")
            }
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            assertEquals("项目", metadata.groupForSession("old")?.name)
            assertNull(metadata.characters.forSession("old"))
            assertTrue(metadata.characters.list().isEmpty())
            assertEquals(AgentDatabase.SCHEMA_VERSION.toLong(), db.connection.longValue("PRAGMA user_version"))
        }
    }

    @Test fun bindForkAndDeletePreserveIndependentStoriesAcrossRestarts() {
        val file = path()
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val library = SessionMetadataStore(db).characters
            for (id in listOf("a", "b", "c")) SqliteRunHistory.create(db, id).close()
            val card = CharacterCard("River", "Island guide", greeting = "Hello", alternatives = listOf("Welcome"),
                lore = listOf(CharacterLore(listOf("port"), "Ships leave at dawn")), source = "raw")
            val saved = assertNotNull(library.save(null, card, portrait = byteArrayOf(1,2,3)))
            val other = assertNotNull(library.save(null, card, favorite = true))
            assertEquals(other, library.list().first())
            val a = library.bindNew("a", saved, "Me", "Visitor", "Welcome")
            val b = library.bindNew("b", saved)
            assertTrue(library.updateStory("a", a, "Myself", "Visitor", "Meet at pier"))
            assertFalse(library.updateStory("a", a, "Someone", "", "stale"))
            assertEquals(b, library.forSession("b"))
            library.inherit("a", "c")
            assertEquals(library.forSession("a"), library.forSession("c"))
            val update = assertNotNull(library.save(saved, card.copy(name = "Tide")))
            assertContentEquals(byteArrayOf(1,2,3), library.portrait(saved.id))
            assertNull(library.save(saved, card))
            assertFalse(library.delete(saved))
            assertTrue(library.delete(update))
            assertEquals(other, library.list().single())
            assertNull(library.portrait(saved.id))
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val library = SessionMetadataStore(db).characters
            val a = assertNotNull(library.forSession("a"))
            assertEquals("Tide", a.card.name)
            assertEquals("", a.card.source)
            assertEquals("Welcome", a.greeting)
            assertEquals("Meet at pier", a.notes)
            assertEquals("", library.forSession("b")?.notes)
            assertTrue(library.updateStory("c", a, "Fork", "", "Different path"))
            assertEquals(a, library.forSession("a"))
        }
    }

    @Test fun invalidInputAndMissingSessionDoNotPoisonDatabase() {
        AgentDatabase.open(path(), BundledSQLiteDriver()).use { db ->
            val library = SessionMetadataStore(db).characters
            val card = CharacterCard("🌱".repeat(64))
            assertFailsWith<IllegalArgumentException> { library.save(null, card.copy(name = card.name + "x")) }
            assertFailsWith<IllegalArgumentException> { library.save(null, card.copy(name = "Jun\u202E")) }
            assertFailsWith<IllegalArgumentException> { library.save(null, card.copy(loreDepth = 65)) }
            assertFailsWith<IllegalArgumentException> { library.save(null, card.copy(loreBudget = -1)) }
            assertFailsWith<IllegalArgumentException> { library.save(null, card.copy(lore = listOf(
                CharacterLore(listOf("sea"), "waves", secondary = listOf(""))))) }
            assertFailsWith<IllegalArgumentException> { library.save(null, card.copy(greeting = "\u0000")) }
            assertFailsWith<IllegalArgumentException> { library.save(null, card, portrait = ByteArray(262145)) }
            val profile = assertNotNull(library.save(null, card))
            assertFailsWith<IllegalArgumentException> { library.bindNew("missing", profile) }
            SqliteRunHistory.create(db, "one").close()
            val bound = library.bindNew("one", profile)
            assertFailsWith<IllegalArgumentException> { library.bindNew("one", profile) }
            assertEquals(bound, library.forSession("one"))
        }
    }
}
