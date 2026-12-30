package io.github.bytejuno.thetacore.voice

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DictationProofreaderTest {
    private class Backend : DictationBackend {
        lateinit var partial: (String) -> Unit
        lateinit var finish: (String?, Int?) -> Unit
        override var endedOnPause = false
        override fun start(partial: (String) -> Unit, finish: (String?, Int?) -> Unit) {
            this.partial = partial
            this.finish = finish
        }
        override fun stop() = Unit
        override fun close() = Unit
    }

    @Test fun onlyFinalVoiceAfterReleaseCanBeSubmittedAndItRetainsTheOriginal() = runTest {
        val backends = mutableListOf<Backend>()
        val prompts = mutableListOf<String>()
        val output = mutableListOf<DictatedText>()
        val reviewer = DictationProofreader(this, { true }, { output.add(it) }) {
            prompts.add(it)
            "明天 3 点。"
        }
        val control = Dictation({ Backend().also(backends::add) }, proofreader = reviewer) { fail() }
        control.start(true, hold = true)
        backends.last().partial("不要发")
        backends.last().finish("明天 3 点", null)
        runCurrent()
        assertTrue(prompts.isEmpty())
        control.slide(true)
        control.release()
        runCurrent()
        assertTrue(prompts.isEmpty())
        control.start(true, hold = true)
        backends.last().partial("中间文字")
        backends.last().finish("明天 3 点", null)
        control.release()
        assertTrue(control.listening && control.processing && control.proofreading)
        assertEquals("明天 3 点", control.preview)
        runCurrent()
        assertEquals(listOf(correctionRequest("明天 3 点")), prompts)
        assertEquals(listOf(DictatedText("明天 3 点", "明天 3 点。")), output)
        assertFalse(control.listening || control.processing || control.proofreading)
    }

    @Test fun invalidOutputAndTimeoutFallBackToTheTranscriptOnce() = runTest {
        val backend = Backend()
        val results = mutableListOf<String>()
        var answer = ""
        val reviewer = DictationProofreader(this, { true }, { results.add(it.edited) }) {
            when (answer) {
                "slow" -> { delay(9_000); "late" }
                "failed" -> error("offline")
                else -> answer
            }
        }
        val control = Dictation({ backend }, proofreader = reviewer) { fail() }
        for (bad in listOf("slow", "failed", "null", "ok 13", "", "this answer is far too long", "/go 12")) {
            answer = bad
            control.start(true)
            backend.finish("go 12", null)
            advanceUntilIdle()
        }
        assertEquals(8_000L, currentTime)
        assertEquals(List(7) { "go 12" }, results)
        assertFalse(control.processing)
    }

    @Test fun replacingOrDismissingTheOwnerAndRevokingConsentDropPendingResults() = runTest {
        val backends = mutableListOf<Backend>()
        var active = true
        var count = 0
        val reviewer = DictationProofreader(this, { active }, { fail() }) {
            count++
            delay(150)
            "hello."
        }
        val control = Dictation({ Backend().also(backends::add) }, proofreader = reviewer) { fail() }
        control.start(true)
        backends.last().finish("hello", null)
        runCurrent()
        control.start(true)
        advanceUntilIdle()
        assertTrue(control.listening)
        backends.last().finish("hello", null)
        runCurrent()
        control.close()
        advanceUntilIdle()
        control.start(true)
        backends.last().finish("hello", null)
        runCurrent()
        active = false
        advanceUntilIdle()
        assertFalse(control.listening)
        control.start(true)
        backends.last().finish("hello", null)
        advanceUntilIdle()
        assertEquals(3, count)
    }

    @Test fun pauseRechecksEligibilityAfterCorrectionAndManualStopOnlyEditsDraft() = runTest {
        var eligible = true
        val backend = Backend().apply { endedOnPause = true }
        val sent = mutableListOf<String>()
        val draft = mutableListOf<String>()
        val reviewer = DictationProofreader(this, { true }, { draft.add(it.edited) }) {
            delay(100)
            "hello."
        }
        val control = Dictation({ backend }, { AssistantPause(1500) { eligible && sent.add(it) } }, reviewer) { fail() }
        control.start(true, tapped = true)
        backend.finish("hello", null)
        runCurrent()
        assertTrue(sent.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf("hello."), sent)
        control.start(true, tapped = true)
        backend.finish("hello", null)
        runCurrent()
        eligible = false
        advanceUntilIdle()
        eligible = true
        control.start(true, tapped = true)
        control.stop()
        backend.finish("hello", null)
        advanceUntilIdle()
        assertEquals(listOf("hello."), sent)
        assertEquals(listOf("hello.", "hello."), draft)
    }

    @Test fun boundedTextSkipsTheModelAndAnUnconfiguredControlNeverSubmits() = runTest {
        val backend = Backend()
        val results = mutableListOf<String>()
        val reviewer = DictationProofreader(this, { true }, { fail() }) { error("unexpected request") }
        val control = Dictation({ backend }, proofreader = reviewer) { results.add(it) }
        for (text in listOf("a", "b".repeat(2001))) {
            control.start(true)
            backend.finish(text, null)
        }
        val trial = Dictation({ backend }) { results.add(it) }
        trial.start(true)
        backend.finish("never sent", null)
        advanceUntilIdle()
        assertEquals(listOf("a", "b".repeat(2001), "never sent"), results)
    }
}
