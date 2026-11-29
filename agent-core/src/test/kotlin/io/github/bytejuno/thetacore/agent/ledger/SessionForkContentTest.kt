package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import org.junit.Test
import java.nio.file.Files
import kotlin.test.*

class SessionForkContentTest {
    @Test fun documentOwnershipIsIndependentAndRejectedForeignContentDoesNotPoisonDatabase() {
        val root = Files.createTempDirectory("fork-content")
        try {
            AgentDatabase.open(root.resolve("agent.db"), BundledSQLiteDriver()).use { db ->
                for (id in listOf("source", "fork", "foreign")) SqliteRunHistory.create(db, id).close()
                val documents = SessionDocumentBlobs(db)
                val owned = documents.put("source", "owned")
                val secret = documents.put("foreign", "foreign")
                val copier = SessionForkContent(db)
                assertFailsWith<IllegalArgumentException> { copier.copy("source", "fork", emptyList(), emptyList(), setOf(secret.id)) }
                assertNull(documents.read("fork", secret.id, 0))
                copier.copy("source", "fork", emptyList(), emptyList(), setOf(owned.id))
                assertEquals("owned", documents.read("fork", owned.id, 0)!!.second.toString(Charsets.UTF_8))
                val store = SqliteInvocationStore.open(db)
                requireNotNull(store.bindCoordinator())("source")
                assertEquals("owned", documents.read("fork", owned.id, 0)!!.second.toString(Charsets.UTF_8))
                store.close()
            }
        } finally { root.toFile().deleteRecursively() }
    }
}
