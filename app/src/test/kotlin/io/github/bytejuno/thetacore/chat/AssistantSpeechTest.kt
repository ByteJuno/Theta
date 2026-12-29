package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import org.junit.Assert.*
import org.junit.Test

class AssistantSpeechTest {
    @Test fun requiresSameEmptyUnchangedAssistantAndIdleSession() {
        val ready = ChatState(loading = false, sessionId = "assistant", acceptedMessages = 5)
        val draft = ChatComposerDraft()
        val version = draft.textVersion
        fun allowed(state: ChatState = ready) = canDeliverAssistantSpeech("assistant", 5, version, state, draft)
        assertTrue(allowed())
        for (blocked in listOf(ready.copy(sessionId = "other"), ready.copy(acceptedMessages = 6),
            ready.copy(loading = true), ready.copy(active = true), ready.copy(pending = true))) {
            assertFalse(allowed(blocked))
        }
        draft.images = listOf(PendingUserImage("id", "image/png", byteArrayOf(1)))
        assertFalse(allowed())
        draft.images = emptyList()
        draft.documents = listOf(ComposerDocument("id", "test.txt", "text/plain", 5, "hello"))
        assertFalse(allowed())
        draft.documents = emptyList()
        draft.importing = true
        assertFalse(allowed())
        draft.importing = false
        assertTrue(allowed())
        draft.edit("text")
        assertFalse(allowed())
        draft.edit("")
        assertFalse(allowed())
    }
}
