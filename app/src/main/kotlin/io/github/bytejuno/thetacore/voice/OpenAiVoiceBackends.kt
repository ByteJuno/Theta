package io.github.bytejuno.thetacore.voice

import android.content.Context
import android.media.MediaPlayer
import io.github.bytejuno.thetacore.R
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal class OpenAiDictationBackend(
    private val credentials: () -> VoiceCredentials,
    private val capture: AudioCaptureSession = AndroidAudioCaptureSession(),
    private val client: OpenAiVoiceClient = OpenAiVoiceClient(),
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : DictationBackend {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var job: Job? = null

    override fun start(partial: (String) -> Unit, finish: (String?, Int?) -> Unit) {
        check(job == null)
        job = scope.launch {
            var text: String? = null
            var error: Int? = null
            try {
                text = withContext(Dispatchers.IO) {
                    val auth = credentials()
                    auth.token() // Reject missing credentials before opening the microphone.
                    val pcm = try { capture.record() } finally { capture.close() }
                    ensureActive()
                    if (pcm.isEmpty() || !hasVoiceSamples(pcm)) throw VoiceFailure(R.string.voice_no_speech)
                    client.transcribe(auth, pcmToWav(pcm))
                }
                if (text.isNullOrBlank()) error = R.string.voice_no_speech
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: VoiceFailure) { error = failure.resource }
            catch (_: SecurityException) { error = R.string.voice_permission }
            catch (_: Exception) { error = R.string.voice_recognition_failed }
            finally { capture.close() }
            ensureActive()
            finish(text, error)
        }
    }

    override fun stop() = capture.stop()
    override fun close() {
        scope.cancel()
        capture.close()
    }
}

internal interface VoiceAudioPlayer {
    suspend fun play(file: File): Boolean
    fun stop()
}

internal class AndroidVoiceAudioPlayer : VoiceAudioPlayer {
    var speed: Float = 1f
    private var player: MediaPlayer? = null

    override suspend fun play(file: File): Boolean = suspendCancellableCoroutine { continuation ->
        val current = MediaPlayer()
        player = current
        fun complete(success: Boolean) {
            if (player !== current) return
            stop()
            if (continuation.isActive) continuation.resume(success)
        }
        current.setOnPreparedListener {
            if (player === current && continuation.isActive) try {
                if (speed != 1f) it.playbackParams = it.playbackParams.setSpeed(speed)
                it.start()
            } catch (_: Exception) { complete(false) }
        }
        current.setOnCompletionListener { complete(true) }
        current.setOnErrorListener { _, _, _ -> complete(false); true }
        // Production calls/cancellation run on Main, as do MediaPlayer callbacks.
        continuation.invokeOnCancellation { if (player === current) stop() }
        try { current.setDataSource(file.absolutePath); current.prepareAsync() }
        catch (_: Exception) { complete(false) }
    }

    override fun stop() {
        val previous = player
        player = null
        previous?.release()
    }
}

internal fun speechChunks(text: String, engine: VoiceEngineMode = VoiceEngineMode.OPENAI_COMPATIBLE): Sequence<String> = sequence {
    val size = when (engine) {
        VoiceEngineMode.QWEN_FLASH, VoiceEngineMode.MIMO, VoiceEngineMode.DOUBAO_TTS,
        VoiceEngineMode.DOUBAO_TTS_V3, VoiceEngineMode.DEEPSEEK -> 400
        VoiceEngineMode.GEMINI -> 650
        VoiceEngineMode.MINIMAX -> 1500
        else -> MAX_TTS_CHARS
    }
    var start = 0
    // Bound the whole operation as well as each individual API request.
    val limit = minOf(text.length, 32000)
    while (start < limit) {
        var end = minOf(start + size, limit)
        if (end < limit) {
            val stop = (end - 1 downTo start + size / 2).firstOrNull { text[it] in ".!?。？！\n" }
            if (stop != null) end = stop + 1
        }
        if (end < text.length && text[end - 1].isHighSurrogate()) end--
        if (end <= start) break
        val chunk = text.substring(start, end)
        if (chunk.isNotBlank()) yield(chunk)
        start = end
    }
}

internal class OpenAiSpeechOutput(
    private val credentials: () -> VoiceCredentials,
    private val cacheDirectory: File,
    private val player: VoiceAudioPlayer = AndroidVoiceAudioPlayer(),
    private val client: OpenAiVoiceClient = OpenAiVoiceClient(),
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : SpeechOutput {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var job: Job? = null
    private val fileLock = Any()
    private var temporary: File? = null
    @Volatile private var closed = false
    override var error: Int? = null
        private set

    override fun speak(text: String, rate: Float, finished: (Boolean) -> Unit) {
        check(job == null && !closed)
        job = scope.launch {
            var success = false
            try {
                require(text.isNotBlank())
                val auth = withContext(Dispatchers.IO) { credentials() }
                val wav = auth.config.ttsEngine == VoiceEngineMode.GEMINI || auth.config.ttsEngine.pcmReading
                if (player is AndroidVoiceAudioPlayer) player.speed = if (wav) rate.coerceIn(.5f, 2f) else 1f
                for (chunk in speechChunks(text, auth.config.ttsEngine)) {
                    val audio = client.speech(auth, chunk, rate)
                    try {
                        val file = withContext(Dispatchers.IO) {
                            synchronized(fileLock) {
                                if (closed) throw CancellationException()
                                cacheDirectory.mkdirs()
                                File.createTempFile("theta-voice-", if (wav) ".wav" else ".mp3", cacheDirectory).also {
                                    temporary = it
                                    it.writeBytes(audio)
                                }
                            }
                        }
                        ensureActive()
                        if (!player.play(file)) throw VoiceFailure(R.string.voice_read_failed)
                    } finally { player.stop(); cleanFile() }
                }
                success = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: VoiceFailure) { error = failure.resource }
            catch (_: Exception) { error = R.string.voice_read_failed }
            finally { player.stop(); cleanFile() }
            ensureActive()
            finished(success)
        }
    }

    private fun cleanFile() = synchronized(fileLock) {
        temporary?.delete()
        temporary = null
    }

    fun stop() {
        closed = true
        scope.cancel()
        player.stop()
        cleanFile()
    }

    override fun close() = stop()
}

internal fun voiceDictation(context: Context, state: VoiceConfigState): DictationBackend {
    if (!state.loaded || state.error != null) throw VoiceFailure(R.string.voice_config_failed)
    return if (state.input.config.asrEngine == VoiceEngineMode.SYSTEM) SystemDictation(context)
    else remoteDictation(state.input.config) {
        OpenAiVoiceConfigStore.forContext(context).credentials(VoiceService.INPUT, state.input.revision)
    }
}

internal fun voiceSpeechOutput(context: Context, state: VoiceConfigState): SpeechOutput {
    if (!state.loaded || state.error != null) throw VoiceFailure(R.string.voice_config_failed)
    return if (state.reading.config.ttsEngine == VoiceEngineMode.SYSTEM) AndroidSpeechOutput(context)
    else OpenAiSpeechOutput({ OpenAiVoiceConfigStore.forContext(context)
        .credentials(VoiceService.READING, state.reading.revision) }, context.cacheDir)
}
