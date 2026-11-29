package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import org.junit.Test
import java.nio.file.Files
import kotlin.test.*

class SessionMetadataStoreTest {
    private fun file() = Files.createTempDirectory("session-metadata").resolve(AgentDatabase.FILE_NAME)
    @Test fun exactVersionTenMigrationPreservesAllStorageAndDurability() {
        val file = file()
        var records = emptyList<InvocationRecord>()
        var blob: BlobRef? = null
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db,"legacy").use { it.append(0,listOf(message(Role.USER,textPart("original history")))) }
            blob = SessionDocumentBlobs(db).put("legacy","blob bytes unchanged")
            MemoryStore(db).save("remember this", sourceSessionId = "legacy")
            SqliteInvocationStore.open(db).use { store ->
                val ledger = InvocationLedger(store,DefinitionGate(),ArgumentsValidator { _, _ -> true })
                val input = InvocationInput(BindingValue.copyOf(callBinding("p","r",null,0,"w")),
                    "chain","legacy","run","step",0,"{}",null,false,Risk.READ,true,"tool")
                assertIs<Mutation.Applied>(ledger.recordInvocation(input)); records = store.records()
            }
            db.transaction {
                db.connection.execute("DROP INDEX sessions_pinned_order")
                db.connection.execute("ALTER TABLE sessions DROP COLUMN custom_title")
                db.connection.execute("ALTER TABLE sessions DROP COLUMN pinned")
                db.connection.execute("PRAGMA user_version=10")
            }
        }
        AgentDatabase.open(file,BundledSQLiteDriver()).use { db ->
            assertEquals(11L,db.connection.longValue("PRAGMA user_version"))
            assertEquals("wal",db.connection.textValue("PRAGMA journal_mode"))
            assertEquals(2L,db.connection.longValue("PRAGMA synchronous"))
            SqliteInvocationStore.open(db).use { assertEquals(records,it.records()) }
            assertEquals("remember this",MemoryStore(db).search().single().content)
            assertEquals("blob bytes unchanged",SessionDocumentBlobs(db).read("legacy",blob!!.id,0)!!.second.toString(Charsets.UTF_8))
            assertEquals(SessionPreview("legacy","original history"),db.sessionPreview("legacy"))
            val metadata = SessionMetadataStore(db)
            metadata.rename("legacy"," 新标题 "); metadata.pin("legacy",true)
            SqliteRunHistory.open(db,"legacy").use { assertEquals(1L,it.revision()); assertEquals("original history",(it.recent().messages.single().parts.single() as ContentPart.Text).text) }
        }
        AgentDatabase.open(file,BundledSQLiteDriver()).use { db ->
            assertEquals("新标题",db.sessionPreview("legacy").title); assertTrue(db.sessionPreview("legacy").pinned)
            SessionMetadataStore(db).rename("legacy","")
            assertEquals("original history",db.sessionPreview("legacy").title)
        }
    }
    @Test fun pinnedPaginationAndSearchReachOlderSessionsWithoutDuplicates() {
        AgentDatabase.open(file(),BundledSQLiteDriver()).use { db ->
            repeat(125) { n -> SqliteRunHistory.create(db,n.toString().padStart(3,'0')).use {
                it.append(0,listOf(message(Role.USER,textPart("preview $n"))))
            } }
            val store = SessionMetadataStore(db)
            store.pin("000",true); store.pin("002",true); store.rename("000","Custom needle")
            val first = store.page(); val second = store.page(first.cursor); val third = store.page(second.cursor)
            assertEquals(listOf("002","000"),first.sessions.take(2).map { it.sessionId })
            assertEquals(125,(first.sessions+second.sessions+third.sessions).map { it.sessionId }.distinct().size)
            assertFalse(third.hasMore)
            assertEquals("000",store.page(query="NEEDLE").sessions.single().sessionId)
            assertEquals("001",store.page(query="preview 1",limit=100).sessions.last().sessionId)
            assertEquals("000",store.page(query="preview 0").sessions.single().sessionId)
            store.pin("000",false); assertEquals("002",store.page().sessions.first().sessionId)
        }
    }
    @Test fun invalidTitlesDoNotPoisonDatabaseAndUnicodeLimitIsByCodePoint() {
        AgentDatabase.open(file(),BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db,"s").close()
            val store = SessionMetadataStore(db)
            for (value in listOf("   ","a\nb","a\u202eb","x".repeat(121),"\ud800"))
                assertFailsWith<IllegalArgumentException> { store.rename("s",value) }
            store.rename("s","🐈".repeat(120)); assertEquals("🐈".repeat(120),db.sessionPreview("s").title)
            store.rename("s",null); assertNull(db.sessionPreview("s").title)
            assertFails { store.rename("missing","title") }; store.pin("s",true)
        }
    }
}
