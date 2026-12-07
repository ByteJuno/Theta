package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.*

class SharedImportPersistenceTest {
    @get:Rule val temp = TemporaryFolder()
    private fun image(id: String) = ComposerImage(id, "image/png", byteArrayOf(1))
    private fun document(id: String) = ComposerDocument(id, "$id.txt", "text/plain", 4, "body")

    @Test fun reservationsCoordinateStoreInstancesAndRetiredSourceSurvivesReopen() {
        val file = temp.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        val driver = BundledSQLiteDriver()
        AgentDatabase.open(file, driver).use { db ->
            SqliteRunHistory.create(db, "session").close()
            val sending = SessionComposerStore(db)
            val sharing = SessionComposerStore(db)
            sending.save("session", ComposerSnapshot("source", "original", emptyList()), emptyList())
            val receipt = ComposerConsumption(setOf("source"), emptySet())
            val first = sending.reserveSubmission("session", receipt)
            val second = sending.reserveSubmission("session", receipt)
            first.close(); first.close()
            val merged = ComposerSnapshot("merged", "original\nincoming", emptyList())
            assertFalse(sharing.saveSharedImport("session", "request", merged, emptyList(), emptyList(), "source"))
            assertNull(sharing.sharedImportSession("request"))
            assertEquals("original", sharing.read("session").text)
            second.close()
            assertTrue(sharing.saveSharedImport("session", "request", merged, emptyList(), emptyList(), "source"))
            assertTrue(sending.isSubmittedConsumed("session", receipt))
        }
        AgentDatabase.open(file, driver).use { db ->
            val drafts = SessionComposerStore(db)
            assertEquals("original\nincoming", drafts.read("session").text)
            assertTrue(drafts.isSubmittedConsumed("session", ComposerConsumption(setOf("source"), emptySet())))
        }
    }

    @Test fun versionNineReceiptsMigrateAndSurviveDeletionWithoutContentAcrossReopen() {
        val file = temp.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        val driver = BundledSQLiteDriver()
        AgentDatabase.open(file, driver).use { db ->
            SqliteRunHistory.create(db, "old").close()
            SessionComposerStore(db).save("old", ComposerSnapshot("v", "private text",
                listOf(image("image")), listOf(document("document"))), emptyList())
            // Reconstruct the exact preceding schema: delivery receipts belonged to parts.
            db.transaction {
                db.connection.execute("DROP TABLE shared_import_receipts")
                db.connection.execute("INSERT INTO composer_parts VALUES('old','share','request',0,NULL)")
                db.connection.execute("DROP TABLE sdk_blobs"); db.connection.execute("PRAGMA user_version=9")
            }
        }
        AgentDatabase.open(file, driver).use { db ->
            val drafts = SessionComposerStore(db)
            assertEquals(AgentDatabase.SCHEMA_VERSION.toLong(), db.connection.longValue("PRAGMA user_version"))
            assertEquals("old", drafts.sharedImportSession("request"))
            assertEquals("private text", drafts.read("old").text)
            assertEquals(0L, db.connection.longValue("SELECT count(*) FROM composer_parts WHERE kind='share'"))
            SqliteInvocationStore.open(db).use { store ->
                InvocationLedger(store, DefinitionGate(), ArgumentsValidator { _, _ -> true }).deleteSession("old")
            }
            assertEquals("old", drafts.sharedImportSession("request"))
            assertEquals(0L, db.connection.longValue("SELECT count(*) FROM composer_parts"))
            assertEquals(0L, db.connection.longValue("SELECT count(*) FROM composer_chunks"))
        }
        AgentDatabase.open(file, driver).use { db ->
            SqliteRunHistory.create(db, "new").close()
            val drafts = SessionComposerStore(db)
            assertEquals("old", drafts.sharedImportSession("request"))
            assertFalse(drafts.saveSharedImport("new", "request", ComposerSnapshot("new-v", "replayed",
                listOf(image("replayed"))), emptyList(), emptyList(), "new-v"))
            assertEquals("", drafts.read("new").text)
            assertTrue(drafts.read("new").images.isEmpty())
        }
    }

    @Test fun fullStoredAttachmentMergeRejectsOverflowWithoutPoisoningStoreOrConsumingRequest() {
        for (documents in listOf(false, true)) {
            val file = temp.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
            AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
                SqliteRunHistory.create(db, "session").close()
                val drafts = SessionComposerStore(db)
                val images = if (documents) emptyList() else (1..4).map { image("old-$it") }
                val docs = if (documents) (1..4).map { document("old-$it") } else emptyList()
                drafts.save("session", ComposerSnapshot("keep", "keep", images, docs), emptyList())
                // A stale surface has not observed the other surface's four stored additions.
                assertFailsWith<IllegalArgumentException> {
                    drafts.saveSharedImport("session", "request", ComposerSnapshot("new", "incoming",
                        if (documents) emptyList() else listOf(image("new")),
                        if (documents) listOf(document("new")) else emptyList()), emptyList(), emptyList(), "keep")
                }
                assertNull(drafts.sharedImportSession("request"))
                val preserved = drafts.read("session")
                assertEquals("keep", preserved.text)
                assertEquals(images.map { it.id }, preserved.images.map { it.id })
                assertEquals(docs.map { it.id }, preserved.documents.map { it.id })
                // A normal capacity failure must leave this open database usable for retry.
                assertTrue(drafts.saveSharedImport("session", "request", ComposerSnapshot("retry", "retried", images, docs),
                    images.map { it.id }, docs.map { it.id }, "keep"))
                assertEquals("retried", drafts.read("session").text)
            }
        }
    }

    @Test fun consumedSourceCannotBeReplacedByFreshShareVersionOrRecordSuccess() {
        val file = temp.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        val driver = BundledSQLiteDriver()
        AgentDatabase.open(file, driver).use { db ->
            SqliteRunHistory.create(db, "session").close()
            val drafts = SessionComposerStore(db)
            drafts.save("session", ComposerSnapshot("sent", "already sent", emptyList()), emptyList())
            db.transaction { drafts.consumeInTransaction("session", ComposerConsumption(setOf("sent"), emptySet())) }
            assertFalse(drafts.saveSharedImport("session", "request",
                ComposerSnapshot("merged", "already sent\nincoming", listOf(image("incoming"))),
                emptyList(), emptyList(), "sent"))
            assertNull(drafts.sharedImportSession("request"))
            assertEquals("", drafts.read("session").text)
            assertTrue(drafts.read("session").images.isEmpty())
        }
        AgentDatabase.open(file, driver).use { db ->
            val drafts = SessionComposerStore(db)
            assertNull(drafts.sharedImportSession("request"))
            assertEquals(setOf("sent"), drafts.consumed("session", "sent", emptyList()).versions)
            // A new unsent edit has its own identity even while the old receipt awaits the UI.
            assertTrue(drafts.saveSharedImport("session", "request",
                ComposerSnapshot("merged-edit", "new edit\nincoming", emptyList()),
                emptyList(), emptyList(), "new-edit"))
            assertEquals("new edit\nincoming", drafts.read("session").text)
            assertEquals("session", drafts.sharedImportSession("request"))
        }
    }
}
