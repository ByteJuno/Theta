package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.ChatState
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class AutoReplySpeechTest {
    private val reply = message(Role.ASSISTANT, textPart("A completed reply"))
    private val running = ChatState(sessionId = "current", active = true, executionId = "run", loading = false)
    private val completed = running.copy(active = false, executionId = null, completedSpeechExecution = "run", messages = listOf(reply))

    @Test fun onlyReadsMatchingCompletionOnce() {
        val speech = AutoReplySpeech()
        assertNull(speech.next(completed, true))
        assertNull(speech.next(running, true))
        assertSame(reply, speech.next(completed, true))
        assertNull(speech.next(completed, true))
    }

    @Test fun hiddenDisabledOrDifferentConversationNeverReadsPastCompletion() {
        val speech = AutoReplySpeech()
        assertNull(speech.next(running, true))
        assertNull(speech.next(running, false))
        assertNull(speech.next(completed, true))
        assertNull(speech.next(running, false))
        assertNull(speech.next(completed, true))
        assertNull(speech.next(running, true))
        assertNull(speech.next(completed.copy(sessionId = "other"), true))
        assertNull(speech.next(completed, true))
    }

    @Test fun requiresSuccessfulUserExecutionAndFinalAssistantText() {
        val speech = AutoReplySpeech()
        val ineligible = listOf(completed.copy(completedSpeechExecution = null),
            completed.copy(completedSpeechExecution = "older-run"),
            completed.copy(messages = listOf(reply, message(Role.USER, textPart("follow-up")))),
            completed.copy(messages = listOf(message(Role.ASSISTANT, textPart(" ")))))
        ineligible.forEach { snapshot ->
            assertNull(speech.next(running, true))
            assertNull(speech.next(snapshot, true))
        }
    }

    @Test fun automaticSpeechIsOffForOldPreferencesAndRoundTripsWithNewFlag() = runBlocking {
        assertFalse(VoiceSerializer.readFrom(Buffer().writeByte(1).writeByte(125)).autoSpeak)
        assertFalse(VoiceSerializer.readFrom(Buffer().writeByte(0).writeByte(100)).enabled)
        val expected = VoicePreference(ratePercent = 125, autoSpeak = true)
        val buffer = Buffer()
        VoiceSerializer.writeTo(expected, buffer)
        assertEquals(expected, VoiceSerializer.readFrom(buffer))
    }
}
