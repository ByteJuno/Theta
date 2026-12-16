package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import io.github.bytejuno.thetacore.agent.run.ChatModelRoute
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.*

class ComposerQueueTest {
    @get:Rule val temp = TemporaryFolder()
    private val driver = BundledSQLiteDriver()
    private val bytes = ByteArray(192_123) { (it % 251).toByte() }
    private val body = "多行文档\n".repeat(7_000)
    private fun initial() = ComposerSnapshot("old", "first", listOf(ComposerImage("image", "image/png", bytes)),
        listOf(ComposerDocument("doc", "note.txt", "text/plain", 7, body)))

    @Test fun queuedAttachmentsSurviveReorderingReopenAndAdmissionWithAnIndependentDraft() {
        val file = temp.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        val first = AgentDatabase.open(file, driver).use { db ->
            SqliteRunHistory.create(db, "s").close()
            val store = SessionComposerStore(db)
            store.save("s", initial(), emptyList())
            val queue = store.queue
            val route = ChatModelRoute("assistant", "compact", "low")
            val first = assertNotNull(queue.moveDraft("s", emptyList(), "old", "first", listOf("image"), listOf("doc"), false, route)).single()
            assertEquals(route, first.modelRoute)
            assertFalse(queue.replace("s", listOf(first), listOf(first.copy(modelRoute = null))))
            assertEquals(2, first.attachments)
            assertNull(queue.moveDraft("s", listOf(first), "old", "first", listOf("image"), listOf("doc"), false))
            store.save("s", initial(), emptyList())
            assertTrue(store.read("s").images.isEmpty())
            assertTrue(store.read("s").documents.isEmpty())
            assertTrue(store.read("s").text.isEmpty())
            val later = ComposerFollowUp("more", "later")
            assertTrue(queue.replace("s", listOf(first), listOf(later, first)))
            assertNull(queue.readHead("s", first))
            assertFalse(queue.replace("s", listOf(first), emptyList()))
            assertTrue(queue.replace("s", listOf(later, first), listOf(first.copy(text = "edited"), later)))
            store.save("s", ComposerSnapshot("new", "private", emptyList()), emptyList())
            first.copy(text = "edited")
        }
        AgentDatabase.open(file, driver).use { db ->
            val store = SessionComposerStore(db)
            val queued = assertNotNull(store.queue.readHead("s", first))
            assertEquals("edited", queued.text)
            assertContentEquals(bytes, queued.images.single().bytes)
            assertEquals(body, queued.documents.single().text)
            assertEquals("private", store.read("s").text)
            db.transaction { store.consumeInTransaction("s", ComposerConsumption(setOf(first.id), emptySet())) }
            assertEquals("later", store.queue.list("s").single().text)
            assertNull(store.queue.list("s").single().modelRoute)
            assertEquals(0L, db.connection.longValue("SELECT count(*) FROM composer_parts WHERE kind='queued-model'"))
            assertTrue(store.readParts("s", first).images.isEmpty())
            assertTrue(store.readParts("s", first).documents.isEmpty())
            assertEquals("private", store.read("s").text)
        }
    }

    @Test fun newTextRowsKeepTheModelEvenAfterMovingBetweenSessionRows() {
        AgentDatabase.open(temp.newFolder().toPath().resolve(AgentDatabase.FILE_NAME), driver).use { db ->
            SqliteRunHistory.create(db, "s").close()
            val q = SessionComposerStore(db).queue
            val first = ComposerFollowUp("main", "one")
            val quick = ComposerFollowUp("quick", "two", modelRoute = ChatModelRoute("cloud", "fast", null))
            assertTrue(q.replace("s", emptyList(), listOf(first, quick)))
            assertEquals(listOf(first, quick), q.list("s"))
            assertTrue(q.replace("s", q.list("s"), listOf(quick.copy(text = "edited"), first)))
            assertEquals(listOf(quick.modelRoute, null), q.list("s").map { it.modelRoute })
            assertFalse(q.replace("s", q.list("s"), listOf(quick.copy(modelRoute = null), first)))
        }
    }

    @Test fun recallPreservesFilesAndTextAndRejectsStaleOrOverCapacityDrafts() {
        AgentDatabase.open(temp.newFolder().toPath().resolve(AgentDatabase.FILE_NAME), driver).use { db ->
            SqliteRunHistory.create(db, "s").close()
            val store = SessionComposerStore(db)
            val q = store.queue
            store.save("s", initial(), emptyList())
            val rows = assertNotNull(q.moveDraft("s", emptyList(), "old", "first", listOf("image"), listOf("doc"), false))
            val entry = rows.single()
            val long = "a".repeat(32_000)
            store.save("s", ComposerSnapshot("long", long, emptyList()), emptyList())
            assertFalse(q.recall("s", rows, entry, "long", long, emptyList(), emptyList()))
            assertEquals(long, store.read("s").text)
            val docs = List(DocumentLimits.PER_MESSAGE) { ComposerDocument("d$it", "file.txt", "text/plain", 4, "body") }
            store.save("s", ComposerSnapshot("full", "work", emptyList(), docs), emptyList())
            val ids = docs.map { it.id }
            assertFalse(q.recall("s", rows, entry, "full", "work", emptyList(), ids))
            assertEquals(rows, q.list("s"))
            store.save("s", ComposerSnapshot("now", "work", emptyList(), docs.take(1)), emptyList(), previousDocuments = ids)
            assertFalse(q.recall("s", rows, entry, "stale", "work", emptyList(), ids.take(1)))
            assertTrue(q.recall("s", rows, entry, "now", "work", emptyList(), ids.take(1)))
            assertTrue(q.list("s").isEmpty())
            val draft = store.read("s")
            assertEquals("work\nfirst", draft.text)
            assertEquals(listOf("body", body), draft.documents.map { it.text })
            assertContentEquals(bytes, draft.images.single().bytes)
            assertNotEquals("image", draft.images.single().id)
            assertFalse(q.replace("s", emptyList(), listOf(entry.copy(images = 0, documents = 0))))
        }
    }

    @Test fun rejectsForgedAttachmentsDuplicateIdentitiesAndStaleWritesWithoutPoisoningDatabase() {
        AgentDatabase.open(temp.newFolder().toPath().resolve(AgentDatabase.FILE_NAME), driver).use { db ->
            SqliteRunHistory.create(db, "s").close()
            val store = SessionComposerStore(db)
            val q = store.queue
            val item = ComposerFollowUp("q", "queued")
            assertFalse(q.replace("gone", emptyList(), listOf(item)))
            assertFalse(q.replace("s", emptyList(), listOf(item, item)))
            assertFalse(q.replace("s", emptyList(), listOf(item.copy(images = 1))))
            assertFalse(q.replace("s", emptyList(), listOf(item.copy(text = "x".repeat(32_001)))))
            val rows = List(MAX_COMPOSER_FOLLOW_UPS) { item.copy(id = "item$it") }
            assertFalse(q.replace("s", emptyList(), rows + item))
            assertTrue(q.replace("s", emptyList(), rows))
            assertFalse(q.replace("s", rows.reversed(), emptyList()))
            assertEquals(rows, q.list("s"))
            assertTrue(q.replace("s", rows, emptyList()))
            assertFalse(q.replace("s", emptyList(), rows))
            assertTrue(q.list("s").isEmpty())
        }
    }
}
