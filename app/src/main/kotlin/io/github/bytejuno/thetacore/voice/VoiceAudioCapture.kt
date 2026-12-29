package io.github.bytejuno.thetacore.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val VOICE_SAMPLE_RATE = 16000
internal const val MAX_VOICE_PCM_BYTES = VOICE_SAMPLE_RATE * 2 * 60

internal fun pcmToWav(pcm: ByteArray): ByteArray {
    require(pcm.size <= MAX_VOICE_PCM_BYTES && pcm.size % 2 == 0)
    return monoPcmWav(pcm, VOICE_SAMPLE_RATE)
}

internal fun monoPcmWav(pcm: ByteArray, sampleRate: Int): ByteArray {
    require(pcm.size <= MAX_TTS_AUDIO_BYTES && pcm.size % 2 == 0 && sampleRate in 8000..48000)
    return ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + pcm.size)
        .put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
        .putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
        .putShort(2).putShort(16).put("data".toByteArray(Charsets.US_ASCII)).putInt(pcm.size).put(pcm).array()
}

internal fun hasVoiceSamples(pcm: ByteArray): Boolean = pcm.indices.step(2).any { i ->
    if (i + 1 >= pcm.size) false else {
        val sample = ((pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()
        kotlin.math.abs(sample) >= 64
    }
}

internal val assistantPauseOptions = listOf(0, 1000, 1500, 2000, 3000)

internal interface AudioCaptureSession {
    val endedOnPause: Boolean get() = false
    fun useAssistantPause(ms: Int) = Unit
    /** Blocking, bounded capture on an IO worker; stop must also work before capture starts. */
    fun record(): ByteArray
    fun stop()
    fun close()
}

/** Ignore leading silence and isolated taps. Only stop after sustained voice and a quiet tail. */
internal class SpeechPauseDetector(silenceMs: Int = 1500) {
    init { require(silenceMs > 0 && silenceMs in assistantPauseOptions) }
    private val samplesUntilPause = VOICE_SAMPLE_RATE * silenceMs / 1000
    private var voiced = 0
    private var quiet = 0
    fun accept(samples: ShortArray, count: Int): Boolean {
        require(count in 1..samples.size)
        var energy = 0L
        for (i in 0 until count) energy += samples[i].toLong() * samples[i]
        if (energy >= count * 350L * 350L) {
            voiced += count
            quiet = 0
        } else {
            quiet += count
            if (voiced < VOICE_SAMPLE_RATE / 5) voiced = 0
        }
        return voiced >= VOICE_SAMPLE_RATE / 5 && quiet >= samplesUntilPause
    }
}

internal class AndroidAudioCaptureSession(
    private val frame: ((ByteArray) -> Unit)? = null,
    private val stopOnSilence: Boolean = false,
) : AudioCaptureSession {
    private val lock = Any()
    @Volatile private var stopped = false
    private var recorder: AudioRecord? = null
    private var silenceMs = if (stopOnSilence) 1500 else 0
    @Volatile override var endedOnPause = false
        private set

    override fun useAssistantPause(ms: Int) {
        require(ms > 0 && ms in assistantPauseOptions)
        silenceMs = ms
    }

    @SuppressLint("MissingPermission") // Dictation checks RECORD_AUDIO; revocation is reported by the backend.
    override fun record(): ByteArray {
        val current = synchronized(lock) {
            if (stopped) return ByteArray(0)
            val minimum = AudioRecord.getMinBufferSize(VOICE_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0)
            try {
                AudioRecord(MediaRecorder.AudioSource.MIC, VOICE_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 4096)).also {
                    recorder = it
                    check(it.state == AudioRecord.STATE_INITIALIZED)
                    it.startRecording()
                    check(it.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                }
            } catch (failure: Exception) { close(); throw failure }
        }
        try {
            val detector = if (silenceMs > 0) SpeechPauseDetector(silenceMs) else null
            val buffer = ShortArray(2048)
            val bytes = ByteArrayOutputStream()
            val deadline = System.nanoTime() + 60_000_000_000L
            while (!stopped && bytes.size() < MAX_VOICE_PCM_BYTES && System.nanoTime() < deadline) {
                val count = current.read(buffer, 0, minOf(buffer.size, (MAX_VOICE_PCM_BYTES - bytes.size()) / 2))
                if (stopped) break
                check(count > 0)
                val block = ByteArray(count * 2)
                ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(buffer, 0, count)
                bytes.write(block)
                frame?.invoke(block)
                if (detector?.accept(buffer, count) == true) {
                    endedOnPause = !stopped && bytes.size() < MAX_VOICE_PCM_BYTES && System.nanoTime() < deadline
                    break
                }
            }
            return bytes.toByteArray()
        } finally { close() }
    }

    override fun stop() {
        synchronized(lock) {
            stopped = true
            try { recorder?.stop() } catch (_: IllegalStateException) { }
        }
    }

    override fun close() = synchronized(lock) {
        stop()
        recorder?.release()
        recorder = null
    }
}
