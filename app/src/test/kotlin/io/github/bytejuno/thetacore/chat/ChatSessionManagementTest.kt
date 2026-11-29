package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Test
import org.junit.Assert.*
import java.io.StringWriter
import java.nio.file.Files

class ChatSessionManagementTest {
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
