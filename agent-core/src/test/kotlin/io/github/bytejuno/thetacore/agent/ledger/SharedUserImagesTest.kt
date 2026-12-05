package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import java.nio.file.Files
import org.junit.Test
import kotlin.test.*

class SharedUserImagesTest {
    private val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(150_000) { (it % 251).toByte() }

    @Test fun legacyRootsSupportBoundedReadsForkOwnershipAndDeletion() {
        val root = Files.createTempDirectory("shared-user-images")
        try { AgentDatabase.open(root.resolve(AgentDatabase.FILE_NAME), BundledSQLiteDriver()).use { db ->
            val images = PrivateImageStore(db)
            for (session in listOf("source", "fork")) {
                SqliteRunHistory.create(db, session).close()
                images.putUserImage(session, "legacy-image", bytes)
            }
            SqliteInvocationStore.open(db).use { store ->
                val ledger = InvocationLedger(store, DefinitionGate(), ArgumentsValidator { _, _ -> true })
                val detached = ledger.readSharedUserImage("legacy-image")!!.second
                assertContentEquals(bytes, detached)
                detached[0] = 0
                assertContentEquals(bytes, ledger.readSharedUserImage("legacy-image")!!.second)
                val result = java.io.ByteArrayOutputStream()
                while (result.size() < bytes.size) {
                    val (ref, chunk) = ledger.readSharedContent("legacy-image", result.size().toLong())
                    assertEquals("legacy-image", ref.id); assertEquals("image/png", ref.mimeType)
                    assertTrue(chunk.size in 1..8192); result.write(chunk)
                }
                assertContentEquals(bytes, result.toByteArray())
                assertTrue(ledger.readSharedContent("legacy-image", bytes.size.toLong()).second.isEmpty())
                assertFailsWith<BlobReadException> { ledger.readSharedContent("legacy-image", -1) }
                assertFailsWith<BlobReadException> { ledger.readSharedContent("legacy-image", 0, 8193) }
                ledger.deleteSession("source")
                assertContentEquals(bytes.copyOfRange(0, 8192), ledger.readSharedContent("legacy-image", 0).second)
                ledger.deleteSession("fork")
                assertFailsWith<BlobReadException> { ledger.readSharedContent("legacy-image", 0) }
            }
        } } finally { root.toFile().deleteRecursively() }
    }

    @Test fun allSupportedUploadFormatsRecoverTheirMimeFromVerifiedBytes() {
        val root = Files.createTempDirectory("shared-image-formats")
        try { AgentDatabase.open(root.resolve(AgentDatabase.FILE_NAME), BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "session").close()
            val formats = mapOf(
                "image/png" to bytes,
                "image/jpeg" to byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1),
                "image/webp" to ("RIFF".toByteArray() + byteArrayOf(1, 0, 0, 0) + "WEBP".toByteArray()),
            )
            for ((index, entry) in formats.entries.withIndex()) {
                PrivateImageStore(db).putUserImage("session", "image-$index", entry.value)
                val (ref, content) = SharedUserImages(db).read("image-$index")!!
                assertEquals(entry.key, ref.mimeType)
                assertContentEquals(entry.value, content)
            }
        } } finally { root.toFile().deleteRecursively() }
    }

    @Test fun collisionsCorruptionAndPrivateAttemptsCannotMasqueradeAsSharedImages() {
        val root = Files.createTempDirectory("shared-image-integrity")
        try { AgentDatabase.open(root.resolve(AgentDatabase.FILE_NAME), BundledSQLiteDriver()).use { db ->
            val images = PrivateImageStore(db)
            for (session in listOf("one", "two")) SqliteRunHistory.create(db, session).close()
            images.putUserImage("one", "collision", bytes)
            images.putUserImage("two", "collision", bytes + 1)
            images.putUserImage("one", "corrupt", bytes)
            images.claim("one", "private-call"); images.save("one", "private-call", bytes)
            SqliteInvocationStore.open(db).use { store ->
                val ledger = InvocationLedger(store, DefinitionGate(), ArgumentsValidator { _, _ -> true })
                assertFailsWith<BlobReadException> { ledger.readSharedContent("collision", 0) }
                assertFailsWith<BlobReadException> { ledger.readSharedContent("private-call", 0) }
                db.connection.execute("UPDATE private_image_chunks SET bytes=x'00' WHERE call_id='user-image:corrupt' AND ordinal=0")
                assertFailsWith<BlobReadException> { ledger.readSharedContent("corrupt", 0) }
            }
        } } finally { root.toFile().deleteRecursively() }
    }
}
