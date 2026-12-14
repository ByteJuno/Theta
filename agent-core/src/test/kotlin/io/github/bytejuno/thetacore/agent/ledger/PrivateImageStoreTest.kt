package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.*

class PrivateImageStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun database(path: java.nio.file.Path) = AgentDatabase.open(path, BundledSQLiteDriver())

    @Test fun galleryUpgradesVersion15WithoutGuessingOldModelOrTime() {
        val path = temporary.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        val old = java.util.UUID.randomUUID().toString()
        val new = java.util.UUID.randomUUID().toString()
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            images.claim("s", old)
            images.save("s", old, byteArrayOf(1))
            images.putUserImage("s", "photo", byteArrayOf(3))
            owner.connection.execute("ALTER TABLE private_image_attempts DROP COLUMN generated_at")
            owner.connection.execute("ALTER TABLE private_image_attempts DROP COLUMN image_model")
            owner.connection.execute("PRAGMA user_version=15")
        }
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            assertEquals(StoredPrivateImage("s", old, 1), images.storedImages().single())
            images.claim("s", new)
            assertEquals(1, images.storedImages().size)
            images.save("s", new, byteArrayOf(2), "art-v2")
            val current = images.storedImages().first()
            assertEquals("art-v2", current.model)
            assertNotNull(current.generatedAt)
            assertFails { images.deleteGeneratedImages(setOf(current.copy(sizeBytes = 22))) }
            assertEquals(1, images.deleteGeneratedImages(setOf(current)))
        }
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            assertNull(images.read("s", new))
            assertFalse(images.claim("s", new))
            assertContentEquals(byteArrayOf(1), images.read("s", old))
            assertContentEquals(byteArrayOf(3), images.readUserImage("s", "photo"))
        }
    }

    @Test fun generatedImageDeletionIsAtomicAndKeepsChargedAttempts() {
        val path = temporary.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        val ids = listOf(java.util.UUID.randomUUID().toString(), java.util.UUID.randomUUID().toString())
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            ids.forEachIndexed { index, id ->
                assertTrue(images.claim("session", id))
                images.save("session", id, byteArrayOf(index.toByte(), 2, 3))
            }
            val stored = images.storedImages()
            assertEquals(2, stored.size)
            assertEquals(2, images.deleteGeneratedImages(stored.toSet()))
            assertTrue(images.storedImages().isEmpty())
            ids.forEach { id ->
                assertNull(images.read("session", id))
                assertFalse(images.claim("session", id))
                assertFailsWith<IllegalStateException> { images.save("session", id, byteArrayOf(1)) }
            }
            assertEquals(2L, owner.connection.longValue("SELECT count(*) FROM private_image_attempts WHERE size IS NULL AND hash=''"))
            assertEquals(0L, owner.connection.longValue("SELECT count(*) FROM private_image_chunks"))
            assertEquals(0, images.deleteGeneratedImages(stored.toSet()))
        }
    }

    @Test fun generatedImageDeletionRejectsUserAttachments() {
        val path = temporary.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            images.putUserImage("session", "photo", byteArrayOf(1, 2, 3))
            val userImage = StoredPrivateImage("session", "user-image:photo", 3)
            assertFails { images.deleteGeneratedImages(setOf(userImage)) }
            assertContentEquals(byteArrayOf(1, 2, 3), images.readUserImage("session", "photo"))
        }
    }

    @Test fun generatedImageDeleteRollbackKeepsBytesAndAttempt() {
        val path = temporary.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        val call = java.util.UUID.randomUUID().toString()
        val bytes = byteArrayOf(9, 4, 2, 1)
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            images.claim("session", call)
            images.save("session", call, bytes)
            val stored = images.storedImages().toSet()
            val failing = PrivateImageStore(owner) { if (it == SqliteWriteStage.AFTER_CONTENT) error("injected") }
            assertFailsWith<IllegalStateException> { failing.deleteGeneratedImages(stored) }
        }
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            assertContentEquals(bytes, images.read("session", call))
            assertEquals(1, images.storedImages().size)
            assertFalse(images.claim("session", call))
        }
    }
    @Test fun saveIsAtomicAcrossChunksAndCommitAcknowledgementFailure() {
        val bytes = ByteArray(150_000) { (it % 251).toByte() }
        for (stage in listOf(SqliteWriteStage.AFTER_CONTENT_CHUNK, SqliteWriteStage.BEFORE_COMMIT, SqliteWriteStage.AFTER_COMMIT)) {
            val path = temporary.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
            database(path).use { owner ->
                var armed = false
                val images = PrivateImageStore(owner) { if (armed && it == stage) error("injected") }
                assertTrue(images.claim("session", "call"))
                armed = true
                assertFailsWith<IllegalStateException> { images.save("session", "call", bytes) }
            }
            database(path).use { owner ->
                val images = PrivateImageStore(owner)
                assertFalse(images.claim("session", "call"))
                if (stage == SqliteWriteStage.AFTER_COMMIT) assertContentEquals(bytes, images.read("session", "call"))
                else {
                    assertNull(images.read("session", "call"))
                    assertEquals(0L, owner.connection.longValue("SELECT count(*) FROM private_image_chunks"))
                }
            }
        }
    }
    @Test fun attemptCommitSurvivesLostAcknowledgementAndImageIsNotLedgerContent() {
        val path = temporary.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        database(path).use { owner ->
            val images = PrivateImageStore(owner) { if (it == SqliteWriteStage.AFTER_COMMIT) error("lost acknowledgement") }
            assertFailsWith<IllegalStateException> { images.claim("session", "call") }
        }
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            assertFalse(images.claim("session", "call"))
            images.save("session", "call", byteArrayOf(1, 2, 3))
            SqliteInvocationStore.open(owner).use { store ->
                val ledger = InvocationLedger(store, DefinitionGate(), ArgumentsValidator { _, _ -> true })
                val hash = owner.connection.textValue("SELECT hash FROM private_image_attempts")
                for (id in listOf("call", hash)) assertFailsWith<BlobReadException> { ledger.readSessionBlob("session", id, 0) }
                assertEquals(0L, owner.connection.longValue("SELECT count(*) FROM contents"))
                assertEquals(0L, owner.connection.longValue("SELECT count(*) FROM record_chunks"))
                SqliteRunHistory.create(owner, "session").use { assertTrue(it.page(null, 40).messages.isEmpty()) }
            }
        }
    }
    @Test fun schemaFourUpgradesWithoutChangingExistingHistory() {
        val path = temporary.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        database(path).use { owner ->
            SqliteRunHistory.create(owner, "existing").close()
            owner.connection.execute("DROP TABLE document_blobs")
            owner.connection.execute("DROP TABLE composer_chunks")
            owner.connection.execute("DROP TABLE composer_parts")
            owner.connection.execute("DROP TABLE run_catalog_chunks")
            owner.connection.execute("DROP TABLE run_catalogs")
            owner.connection.execute("DROP TABLE private_image_chunks")
            owner.connection.execute("DROP TABLE private_image_attempts")
            owner.connection.execute("DROP TABLE shared_import_receipts")
            owner.connection.execute("DROP TABLE memories"); owner.connection.execute("DROP TABLE memory_settings"); owner.connection.execute("DROP TABLE sdk_blobs"); owner.connection.execute("PRAGMA user_version=4")
        }
        database(path).use { owner ->
            assertEquals(listOf("existing"), owner.sessionIds())
            assertTrue(PrivateImageStore(owner).claim("existing", "call"))
            assertEquals(AgentDatabase.SCHEMA_VERSION.toLong(), owner.connection.longValue("PRAGMA user_version"))
        }
    }
    @Test fun corruptImageFailsClosedWithoutResettingAttempt() {
        val path = temporary.newFolder().toPath().resolve(AgentDatabase.FILE_NAME)
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            assertTrue(images.claim("session", "call")); images.save("session", "call", byteArrayOf(1, 2, 3))
            owner.connection.execute("UPDATE private_image_chunks SET bytes=x'040506'")
            assertFailsWith<IllegalStateException> { images.read("session", "call") }
        }
        database(path).use { owner ->
            val images = PrivateImageStore(owner)
            assertFalse(images.claim("session", "call"))
            assertFailsWith<IllegalStateException> { images.read("session", "call") }
        }
    }
}
