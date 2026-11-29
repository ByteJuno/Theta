package io.github.bytejuno.thetacore.entry

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.EntryRequest
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class QuickEntrySessionTest {
    @Test fun quickAndFullSurfacesShareOwnerDraftAndDurableSessionWithoutModelAdmission() = runBlocking {
        val root = Files.createTempDirectory("quick-entry").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var modelAdmissions = 0
        try {
            val service = HostToolBridgeRoot(budget).initialize { store }
            val owner = ChatSessionOwner(scope, { service }, { modelAdmissions++; error("No model configured") })
            owner.open().join()
            val id = requireNotNull(owner.state.value.sessionId)
            val quick = owner.composerDrafts
            importSharedContent(SharedContent("shared draft", emptyList()), quick[id]) { error("No attachments") }
            quick.checkpoint()
            val full = owner.composerDrafts
            assertSame(quick, full); assertSame(quick[id], full[id])
            full[id].edit("edited from main"); full.checkpoint()
            assertEquals("edited from main", quick[id].input)
            val entry = owner.entrySessions.open(EntryRequest("", id))
            entry.close()
            assertEquals(id, owner.state.value.sessionId)
            assertEquals(0L, owner.state.value.acceptedMessages)
            assertEquals(0, modelAdmissions); assertTrue(owner.state.value.messages.isEmpty())
            val restored = ChatComposerDrafts { store.composerDrafts }
            assertEquals("edited from main", restored[id].input)
            owner.newSession().join()
            assertEquals("", full[owner.state.value.sessionId].input)
            owner.select(id).join()
            assertEquals("edited from main", full[id].input)
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close(); root.deleteRecursively() }
    }
}
