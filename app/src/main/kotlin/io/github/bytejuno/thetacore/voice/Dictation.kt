package io.github.bytejuno.thetacore.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.R
import kotlinx.coroutines.*

internal interface DictationBackend {
    val endedOnPause: Boolean get() = false
    fun useAssistantPause(ms: Int) = Unit
    fun start(partial: (String) -> Unit, finish: (String?, Int?) -> Unit)
    fun reportLevel(report: (Float) -> Unit) = Unit
    fun stop()
    fun close()
}

internal fun appendDictation(draft: String, result: String): String {
    val words = result.trim()
    if (words.isEmpty()) return draft
    return if (draft.isEmpty() || draft.last().isWhitespace()) draft + words else "$draft $words"
}

internal class AssistantPause(val ms: Int, val deliver: (String) -> Boolean)

internal class Dictation(
    private val create: () -> DictationBackend,
    private val preparePause: () -> AssistantPause? = { null },
    private val proofreader: DictationProofreader? = null,
    private val append: (String) -> Unit,
) {
    private var backend: DictationBackend? = null
    var listening by mutableStateOf(false)
        private set
    var speechLevel by mutableFloatStateOf(0f)
        private set
    var preview by mutableStateOf("")
        private set
    var error by mutableStateOf<Int?>(null)
        private set
    var holding by mutableStateOf(false)
        private set
    var cancelling by mutableStateOf(false)
        private set
    var processing by mutableStateOf(false)
        private set
    private var pending: String? = null
    private var proofreadJob: Job? = null
    var proofreading by mutableStateOf(false)
        private set

    fun start(granted: Boolean, hold: Boolean = false, tapped: Boolean = false) {
        close()
        error = null
        if (!granted) { error = R.string.voice_permission; return }
        try {
            val current = create()
            backend = current
            // Hold gestures, external wakeup requests and the settings trial cannot arm delivery.
            val pause = if (tapped && !hold) preparePause() else null
            pause?.let { current.useAssistantPause(it.ms) }
            listening = true
            holding = hold
            current.reportLevel { if (backend === current) speechLevel = it }
            current.start({ if (backend === current) preview = it }) finished@{ result, failure ->
                if (backend === current) {
                    if (holding && failure == null && !result.isNullOrBlank()) {
                        pending = result
                        preview = result
                        backend = null
                        current.close()
                        return@finished
                    }
                    val automatic = !processing && current.endedOnPause
                    close()
                    error = failure
                    if (failure == null && !result.isNullOrBlank()) {
                        deliver(result, pause.takeIf { automatic })
                    }
                }
            }
        } catch (failure: VoiceFailure) { fail(failure.resource) }
        catch (_: SecurityException) { fail(R.string.voice_permission) }
        catch (_: RuntimeException) { fail(R.string.voice_recognizer_missing) }
    }

    fun stop() {
        if (!listening || processing) return
        processing = true
        try { backend?.stop() } catch (_: RuntimeException) { fail(R.string.voice_recognition_failed) }
    }

    fun slide(cancel: Boolean) { if (holding) cancelling = cancel }

    fun release(aborted: Boolean = false) {
        if (!holding) return
        if (aborted || cancelling) { close(); return }
        holding = false
        val words = pending
        if (words != null) { close(); deliver(words, null) } else stop()
    }

    private fun deliver(words: String, pause: AssistantPause?) {
        val reviewer = proofreader
        if (reviewer == null || words.trim().length !in 2..2000) {
            if (pause?.deliver?.invoke(words) != true) append(words)
            return
        }
        if (!reviewer.active()) return
        preview = words
        listening = true
        processing = true
        proofreading = true
        // Install the handle before a provider can finish synchronously on the main dispatcher.
        val job = reviewer.scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!reviewer.active()) return@launch
                val edited = reviewer.refine(words)
                ensureActive()
                if (proofreadJob !== coroutineContext.job || !reviewer.active()) return@launch
                proofreadJob = null
                close()
                if (pause?.deliver?.invoke(edited) != true) reviewer.accept(DictatedText(words, edited))
            } finally {
                if (proofreadJob === coroutineContext.job) {
                    proofreadJob = null
                    close()
                }
            }
        }
        proofreadJob = job
        if (!job.start()) close()
    }

    private fun fail(reason: Int) { close(); error = reason }

    fun close() {
        val previous = backend
        backend = null
        val job = proofreadJob
        proofreadJob = null
        job?.cancel()
        proofreading = false
        holding = false
        cancelling = false
        processing = false
        pending = null
        listening = false
        speechLevel = 0f
        preview = ""
        previous?.close()
    }
}

internal class SystemDictation(context: Context) : DictationBackend {
    private var level: ((Float) -> Unit)? = null
    override fun reportLevel(report: (Float) -> Unit) { level = report }
    private val recognizer = checkNotNull(externalRecognizer(context))
    override fun start(partial: (String) -> Unit, finish: (String?, Int?) -> Unit) {
        fun first(bundle: Bundle?) = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(partialResults: Bundle?) { first(partialResults)?.let(partial) }
            override fun onResults(results: Bundle?) {
                val text = first(results)
                finish(text, if (text.isNullOrBlank()) R.string.voice_no_speech else null)
            }
            override fun onError(error: Int) = finish(null, when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.voice_permission
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.voice_no_speech
                else -> R.string.voice_recognition_failed
            })
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                if (rmsdB.isFinite()) level?.invoke((rmsdB / 10f).coerceIn(0f, 1f))
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
    }
    override fun stop() = recognizer.stopListening()
    override fun close() = recognizer.destroy()
}
