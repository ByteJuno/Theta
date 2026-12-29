package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import java.nio.file.Files
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VoiceTest {
    private class Recognition : DictationBackend {
        lateinit var partial: (String) -> Unit
        lateinit var finish: (String?, Int?) -> Unit
        override var endedOnPause = false
        var silence = 0
        override fun useAssistantPause(ms: Int) { silence = ms }
        var stops = 0
        var closes = 0
        lateinit var level: (Float) -> Unit
        override fun reportLevel(report: (Float) -> Unit) { level = report }
        override fun start(partial: (String) -> Unit, finish: (String?, Int?) -> Unit) {
            this.partial = partial
            this.finish = finish
        }
        override fun stop() { stops++ }
        override fun close() { closes++ }
    }

    @Test fun onlyAConfirmedNaturalPauseDeliversOnce() {
        val sources = mutableListOf<Recognition>()
        val draft = mutableListOf<String>()
        val sent = mutableListOf<String>()
        var allowed = true
        val control = Dictation({ Recognition().also(sources::add) }, {
            AssistantPause(2000) { text -> allowed && sent.add(text) }
        }) { draft.add(it) }
        control.start(true, tapped = true)
        val backend = sources.last()
        assertEquals(2000, backend.silence)
        backend.partial("partial")
        assertTrue(sent.isEmpty())
        backend.endedOnPause = true
        backend.finish("final", null)
        backend.finish("repeat", null)
        assertEquals(listOf("final"), sent)
        assertTrue(draft.isEmpty())

        control.start(true, tapped = true)
        sources.last().finish("deadline", null)
        control.start(true, tapped = true)
        control.stop()
        sources.last().apply { endedOnPause = true; finish("manual", null) }
        control.start(true, tapped = true)
        allowed = false
        sources.last().apply { endedOnPause = true; finish("changed", null) }
        assertEquals(listOf("deadline", "manual", "changed"), draft)
        assertEquals(listOf("final"), sent)
    }

    @Test fun externalWakeHoldCancellationAndErrorsCannotAutoSend() {
        val sources = mutableListOf<Recognition>()
        val draft = mutableListOf<String>()
        val control = Dictation({ Recognition().also(sources::add) }, {
            AssistantPause(1000) { fail("unexpected delivery"); true }
        }) { draft.add(it) }
        control.start(true)
        sources.last().apply { assertEquals(0, silence); endedOnPause = true; finish("wake", null) }
        control.start(true, hold = true, tapped = true)
        sources.last().apply { assertEquals(0, silence); endedOnPause = true; finish("hold", null) }
        control.release()
        control.start(true, tapped = true)
        control.close()
        sources.last().apply { endedOnPause = true; finish("late", null) }
        control.start(true, tapped = true)
        sources.last().apply { endedOnPause = true; finish("partial", R.string.voice_recognition_failed) }
        control.start(true, tapped = true)
        sources.last().apply { endedOnPause = true; finish("  ", null) }
        assertEquals(listOf("wake", "hold"), draft)
    }

    @Test fun lateVolumeEventsCannotChangeTheNextListeningSession() {
        val sources = mutableListOf<Recognition>()
        val input = Dictation({ Recognition().also { sources += it } }) { fail() }
        input.start(true)
        sources.first().level(0.75f)
        assertEquals(0.75f, input.speechLevel)
        input.start(true)
        sources.first().level(1f)
        assertEquals(0f, input.speechLevel)
        sources.last().level(0.5f)
        assertEquals(0.5f, input.speechLevel)
        input.close()
        assertEquals(0f, input.speechLevel)
    }

    @Test fun deniedPermissionNeverOpensRecorderAndMissingServiceLeavesDraftIntact() {
        var attempts = 0
        val input = Dictation({ attempts++; error("No recognition service") }) { fail("Unexpected transcript") }
        input.start(false)
        assertEquals(R.string.voice_permission, input.error)
        assertEquals(0, attempts)
        input.start(true)
        assertEquals(R.string.voice_recognizer_missing, input.error)
        assertFalse(input.listening)
        val revoked = Dictation({ throw SecurityException() }) { fail() }
        revoked.start(true)
        assertEquals(R.string.voice_permission, revoked.error)
    }

    @Test fun onlyFinalResultAppendsOnceToTheLatestDraft() {
        val backend = Recognition()
        var draft = "initial"
        val input = Dictation({ backend }) { draft = appendDictation(draft, it) }
        input.start(true)
        backend.partial("par")
        assertEquals("par", input.preview)
        assertEquals("initial", draft)
        draft = "edited"
        input.stop()
        assertEquals(1, backend.stops)
        backend.finish(" final ", null)
        backend.finish("duplicate", null)
        assertEquals("edited final", draft)
        assertFalse(input.listening)
        assertEquals(1, backend.closes)
    }

    @Test fun holdPreviewDisappearsOnBackAndLateResultsStayDiscarded() {
        val backend = Recognition()
        val input = Dictation({ backend }) { fail("Cancelled input must not edit the draft") }
        input.start(true, hold = true)
        backend.partial("preview")
        assertTrue(input.holding)
        assertEquals("preview", input.preview)
        input.release(aborted = true)
        backend.finish("late", null)
        assertFalse(input.holding)
        assertFalse(input.listening)
        assertEquals("", input.preview)
        assertEquals(1, backend.closes)
    }

    @Test fun holdDefersEarlyTranscriptsAndCanDiscardOnSlideOrInterruption() {
        val results = mutableListOf<String>()
        val backends = mutableListOf<Recognition>()
        val input = Dictation({ Recognition().also { backends += it } }) { results += it }
        input.start(true, hold = true)
        backends.last().finish("early", null)
        assertTrue(results.isEmpty())
        input.slide(true)
        input.release()
        assertFalse(input.listening)
        assertEquals(1, backends.last().closes)
        input.start(true, hold = true)
        input.release(aborted = true)
        backends.last().finish("late", null)
        assertTrue(results.isEmpty())
        input.start(true, hold = true)
        backends.last().finish("kept", null)
        input.slide(true)
        input.slide(false)
        input.release()
        assertEquals(listOf("kept"), results)
    }

    @Test fun releasingHoldStopsOnceAndOnlySuccessfulFinalWordsAreAccepted() {
        val results = mutableListOf<String>()
        val backends = mutableListOf<Recognition>()
        val input = Dictation({ Recognition().also { backends += it } }) { results += it }
        input.start(true, hold = true)
        input.release()
        input.stop()
        assertTrue(input.processing)
        assertEquals(1, backends.last().stops)
        backends.last().finish("complete", null)
        assertFalse(input.processing)
        input.start(true, hold = true)
        backends.last().finish("partial", R.string.voice_recognition_failed)
        input.release()
        assertEquals(listOf("complete"), results)
    }

    @Test fun retiringInputDiscardsLateResults() {
        val backend = Recognition()
        val input = Dictation({ backend }) { fail("Old session callback") }
        input.start(true)
        input.close()
        backend.partial("late")
        backend.finish("late", null)
        assertEquals("", input.preview)
    }

    @Test fun speechUsesVisibleMarkdownLabelsAndSkipsFencedCode() {
        val source = "# Title\n\n**Hello** [reader](https://example.org)\n\n~~~kotlin\nsecret code\n~~~"
        assertEquals("Title\nHello reader\nCode omitted.", spokenReply(message(Role.ASSISTANT, textPart(source)), "Code omitted."))
    }

    @Test fun indentedCodeInSeparatePartIsNotReadAsParagraphContinuation() {
        val reply = message(Role.ASSISTANT, textPart("Example:"), textPart("    sample_code()"), textPart("Next."))
        assertEquals("Example:\nCode omitted.\nNext.", spokenReply(reply, "Code omitted."))
    }

    private class Output : SpeechOutput {
        lateinit var finished: (Boolean) -> Unit
        var closes = 0
        override fun speak(text: String, rate: Float, finished: (Boolean) -> Unit) {
            assertEquals(1.5f, rate, 0f)
            this.finished = finished
        }
        override fun close() { closes++ }
    }

    @Test fun changingReplyStopsOldEngineAndIgnoresLateCompletion() {
        val engines = mutableListOf<Output>()
        val reader = ReplyReader { Output().also(engines::add) }
        val first = Any()
        val second = Any()
        reader.toggle(first, "one", 1.5f)
        reader.toggle(second, "two", 1.5f)
        engines.first().finished(false)
        assertSame(second, reader.current)
        assertFalse(reader.failed)
        reader.toggle(second, "two", 1.5f)
        assertNull(reader.current)
        assertEquals(listOf(1, 1), engines.map { it.closes })
        reader.toggle(first, "one", 1.5f)
        reader.close()
        engines.last().finished(true)
        assertEquals(1, engines.last().closes)
        assertNull(reader.current)
    }

    @Test fun preferencesSerializeConcurrentEditsAndRecoverCorruptBytes() = runBlocking {
        val directory = Files.createTempDirectory("theta-voice").toFile()
        val store = VoicePreferences.inDirectory(directory)
        coroutineScope {
            launch { store.updateData { it.copy(enabled = false) } }
            launch { store.updateData { it.copy(ratePercent = 150) } }
        }
        assertEquals(VoicePreference(false, 150), store.data.first())
        val saved = directory.resolve("voice-preferences")
        val reopened = Files.createTempDirectory("theta-voice-reopen").toFile()
        saved.copyTo(reopened.resolve(saved.name))
        assertEquals(VoicePreference(false, 150), VoicePreferences.inDirectory(reopened).data.first())

        val broken = Files.createTempDirectory("theta-voice-corruption").toFile()
        broken.resolve(saved.name).writeBytes(byteArrayOf(12, 3, 5))
        assertEquals(VoicePreference(), VoicePreferences.inDirectory(broken).data.first())
    }
}
