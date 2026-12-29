package io.github.bytejuno.thetacore.voice

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import io.github.bytejuno.thetacore.R
import java.io.File
import kotlinx.coroutines.*

/** Decode the selected document locally. A private temporary file also supports non-seekable providers. */
internal suspend fun decodeVoiceFile(context: Context, uri: Uri): List<ByteArray> = withContext(Dispatchers.IO) {
    require(uri.scheme == "content")
    val temporary = File.createTempFile("theta-asr-", ".audio", context.cacheDir)
    try {
        context.contentResolver.openInputStream(uri)!!.use { input ->
            temporary.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var total = 0
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > 64 * 1024 * 1024) throw VoiceFailure(R.string.file_voice_limit)
                    output.write(buffer, 0, n)
                }
            }
        }
        val source = MediaExtractor()
        try {
            source.setDataSource(temporary.absolutePath)
            val index = (0 until source.trackCount).first { track ->
                source.getTrackFormat(track).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            val format = source.getTrackFormat(index)
            if (format.getLong(MediaFormat.KEY_DURATION, 0) > MAX_FILE_MINUTES * 60_000_000L)
                throw VoiceFailure(R.string.file_voice_limit)
            source.selectTrack(index)
            withTimeoutOrNull(90_000) { decode(source, format) } ?: throw VoiceFailure(R.string.file_voice_format)
        } finally { source.release() }
    } finally { temporary.delete() }
}

private suspend fun decode(source: MediaExtractor, format: MediaFormat): List<ByteArray> {
    val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
    val decoder = MediaCodec.createDecoderByType(mime)
    try {
        decoder.configure(format, null, null, 0)
        decoder.start()
        var ended = false
        var samples: FileSamples? = null
        val info = MediaCodec.BufferInfo()
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!ended) {
                val input = decoder.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    val buffer = requireNotNull(decoder.getInputBuffer(input))
                    val count = source.readSampleData(buffer, 0)
                    if (count < 0) {
                        ended = true
                        decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        decoder.queueInputBuffer(input, 0, count, source.sampleTime, 0)
                        source.advance()
                    }
                }
            }
            val output = decoder.dequeueOutputBuffer(info, 10_000)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                require(samples == null)
                val actual = decoder.outputFormat
                require(actual.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_16BIT)
                samples = FileSamples(actual.getInteger(MediaFormat.KEY_SAMPLE_RATE), actual.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            } else if (output >= 0) {
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val data = requireNotNull(decoder.getOutputBuffer(output))
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        requireNotNull(samples).feed(data)
                    }
                } finally { decoder.releaseOutputBuffer(output, false) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        return requireNotNull(samples).finish()
    } finally { decoder.release() }
}
