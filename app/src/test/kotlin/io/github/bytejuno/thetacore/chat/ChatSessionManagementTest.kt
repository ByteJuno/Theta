package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Test
import org.junit.Assert.*
import java.io.StringWriter
import java.io.FilterWriter
import java.io.IOException
import java.nio.file.Files

class ChatSessionManagementTest {
    @Test fun drawerSearchDoesNotReplaceOrFreezeTheOpenConversationTitle() = runBlocking {
        AndroidAgentStore.open(Files.createTempDirectory("title-scope").toFile(), BundledSQLiteDriver()).use { store ->
            store.createHistory("s").use { it.append(0, listOf(message(Role.USER, textPart("Original question")))) }
            val state = MutableStateFlow(ChatState(loading = false, sessionId = "s"))
            val manager = ChatSessionManagement(state, { action -> launch { action() } }, { store }, { null })
            manager.search("does-not-match").join()
            assertTrue(state.value.sessions.isEmpty())
            assertEquals("Original question", state.value.conversationTitle)
            manager.rename("s", "New title").join()
            assertEquals("New title", state.value.conversationTitle)
            assertNull(state.value.copy(sessionId = "another").conversationTitle)
            assertTrue(state.value.sessions.isEmpty())
        }
    }

    @Test fun olderSearchTakingTheGateLastCannotReplaceTheLatestPage() = runBlocking {
        val directory = Files.createTempDirectory("search-order").toFile()
        AndroidAgentStore.open(directory, BundledSQLiteDriver()).use { store ->
            for (word in listOf("old", "new")) {
                store.createHistory(word).use { it.append(0, listOf(message(Role.USER, textPart(word)))) }
            }
            val state = MutableStateFlow(ChatState(loading = false))
            val gate = Mutex()
            val manager = ChatSessionManagement(state, { action ->
                launch(start = CoroutineStart.LAZY) { gate.withLock { action() } }
            }, { store }, { null })
            val old = manager.search("old")
            val latest = manager.search("new")
            latest.join()
            old.join()
            assertEquals(listOf("new"), state.value.sessions.map { it.sessionId })
        }
    }

    @Test fun failedExportPreservesPickerDocumentAndCleansOnlyAnOwnedNewDocument() = runBlocking {
        val directory = Files.createTempDirectory("export-destination").toFile()
        AndroidAgentStore.open(directory, BundledSQLiteDriver()).use { store ->
            store.createHistory("s").use { it.append(0, listOf(message(Role.USER, textPart("hello")))) }
            val state = MutableStateFlow(ChatState(loading = false))
            val manager = ChatSessionManagement(state, { action -> launch { action() } }, { store }, { null })
            val existing = directory.resolve("existing.md").apply { writeText("original contents") }
            manager.export("s", { error("credentials unavailable") }, { existing.writer() }).join()
            assertEquals(R.string.session_export_failed, state.value.error)
            assertTrue(existing.exists())
            assertEquals("original contents", existing.readText())

            fun partialWriter(file: java.io.File) = object : FilterWriter(file.writer()) {
                override fun write(buffer: CharArray, offset: Int, length: Int) {
                    out.write(buffer, offset, 1)
                    throw IOException("destination stopped accepting data")
                }
            }
            manager.export("s", { ExportRedactor() }, { partialWriter(existing) }).join()
            assertEquals(R.string.session_export_failed, state.value.error)
            assertTrue(existing.exists())
            assertEquals("#", existing.readText())

            val created = Files.createTempFile(directory.toPath(), "owned-", ".md").toFile()
            manager.export("s", { ExportRedactor() }, { partialWriter(created) }, { Files.delete(created.toPath()) }).join()
            assertEquals(R.string.session_export_failed, state.value.error)
            assertFalse(created.exists())
        }
    }

    @Test fun exportTitleRedactsRawTextBeforeCompactingOrNormalizing() = runBlocking {
        AndroidAgentStore.open(Files.createTempDirectory("session-safe-title").toFile(),BundledSQLiteDriver()).use { store ->
            val key="configured"+"q".repeat(80)
            for ((id,parts) in listOf("long" to listOf(textPart(key)),
                "split" to listOf(textPart(key.take(40)),textPart(key.drop(40))),
                "multiline" to listOf(textPart("prefix\npassword:\nprivate-title\nordinary")))) {
                store.createHistory(id).use { it.append(0,listOf(message(Role.USER,*parts.toTypedArray()))) }
                val state=MutableStateFlow(ChatState(loading=false))
                val manager=ChatSessionManagement(state,{action -> launch { action() }},{store},{null})
                val out=StringWriter()
                manager.export(id,{ExportRedactor(listOf(key))},{out},{fail("export failed")}).join()
                assertNull(state.value.error)
                assertFalse(out.toString().contains(key.take(30)))
                assertFalse(out.toString().contains("private-title"))
                assertTrue(out.toString().startsWith("# "))
            }
        }
    }
    @Test fun exportedDocumentsOmitExcerptsMetadataAndAttachmentOnlyDefaultTitles() = runBlocking {
        AndroidAgentStore.open(Files.createTempDirectory("session-export-document").toFile(),BundledSQLiteDriver()).use { store ->
            for ((id,prompt) in listOf("with-text" to "ordinary question", "only-document" to "")) {
                store.createHistory(id).use { h ->
                    val text=documentMessage(prompt,listOf(ComposerDocument("doc","private-file.txt","text/plain",16,"private-excerpt")),store.documentBlobs,id)
                    h.append(0,listOf(message(Role.USER,textPart(text))))
                }
                val state=MutableStateFlow(ChatState(loading=false))
                val manager=ChatSessionManagement(state,{action -> launch { action() }},{store},{null})
                val out=StringWriter()
                manager.export(id,{ExportRedactor()},{out},{fail("export failed")}).join()
                assertNull(state.value.error)
                for (privateText in listOf("private-excerpt","private-file","blobId","sourceBytes","blob_read","Attached document")) assertFalse(privateText,out.toString().contains(privateText))
                assertTrue(out.toString().contains("[Attachment omitted]"))
                if (prompt.isNotEmpty()) assertTrue(out.toString().contains(prompt))
            }
        }
    }
    @Test fun searchPinRenameAndExportDoNotSwitchOrTruncateSelectedSession() = runBlocking {
        AndroidAgentStore.open(Files.createTempDirectory("session-ui").toFile(),BundledSQLiteDriver()).use { store ->
            repeat(80) { n -> store.createHistory(n.toString().padStart(3,'0')).use { it.append(0,listOf(message(Role.USER,textPart("preview $n")))) } }
            store.openHistory("079").use { selected ->
                val state=MutableStateFlow(ChatState(loading=false,sessionId="079"))
                val gate=Mutex()
                val manager=ChatSessionManagement(state,{ action -> launch { gate.withLock { action() } } },{store},{selected})
                manager.search("").join(); assertEquals(50,state.value.sessions.size)
                manager.more().join(); assertEquals(80,state.value.sessions.size)
                manager.rename("000","重要事项").join(); manager.pin("000",true).join()
                assertEquals("000",state.value.sessions.first().sessionId)
                manager.search("重要").join(); assertEquals("重要事项",state.value.sessions.single().title)
                manager.search("preview 0").join(); assertEquals("000",state.value.sessions.single().sessionId)
                manager.rename("000",null).join(); assertEquals("preview 0",state.value.sessions.single().title)
                val out=StringWriter()
                manager.export("000",{ExportRedactor()},{out},{fail("successful export must not clean")}).join()
                assertTrue(out.toString().contains("preview 0")); assertEquals("079",state.value.sessionId)
                assertEquals(R.string.session_export_saved,state.value.notice); assertFalse(state.value.loading)
                val currentOut=StringWriter()
                manager.export("079",{ExportRedactor()},{currentOut},{}).join()
                assertTrue(currentOut.toString().contains("preview 79")); assertEquals(1L,selected.revision())
            }
        }
    }
    @Test fun unreadableCredentialsWriteFailureAndStaleActivePickerResultFailClosed() = runBlocking {
        AndroidAgentStore.open(Files.createTempDirectory("session-export-failure").toFile(),BundledSQLiteDriver()).use { store ->
            store.createHistory("s").use { it.append(0,listOf(message(Role.USER,textPart("private")))) }
            val state=MutableStateFlow(ChatState(loading=false,sessionId="s"))
            val manager=ChatSessionManagement(state,{action -> launch { action() }},{store},{null})
            var opened=0;var cleaned=0
            manager.export("s",{error("credentials unavailable")},{opened++;StringWriter()},{cleaned++}).join()
            assertEquals(0,opened);assertEquals(1,cleaned);assertEquals(R.string.session_export_failed,state.value.error)
            manager.export("s",{ExportRedactor()},{opened++;throw java.io.IOException("full")},{cleaned++}).join()
            assertEquals(1,opened);assertEquals(2,cleaned);assertFalse(state.value.loading)
            state.value=state.value.copy(active=true)
            manager.export("s",{ExportRedactor()},{opened++;StringWriter()},{cleaned++}).join()
            assertEquals(1,opened);assertEquals(3,cleaned);assertTrue(state.value.active)
        }
    }
    @Test fun groupingPinsFirstAndSearchMatchesCustomAndDefaultWithoutDuplicates() {
        val pinned=SessionPreview("legacy","default needle","Renamed",true)
        val other=SessionPreview("other","another")
        assertEquals(listOf(SessionDay.PINNED,SessionDay.EARLIER),groupedSessions(listOf(other,pinned),"").keys.toList())
        for (query in listOf("renamed","NEEDLE")) assertEquals(listOf(pinned),groupedSessions(listOf(other,pinned),query).values.flatten())
    }
}
