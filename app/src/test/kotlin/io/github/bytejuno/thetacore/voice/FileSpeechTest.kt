package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileSpeechTest {
    @get:Rule val temp = TemporaryFolder()
    private fun pcm(frames: Int, channels: Int = 1, level: Int = 512): ByteBuffer =
        ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(frames) {
                putShort(level.toShort())
                if (channels == 2) putShort((level * 3).toShort())
            }
            flip()
        }

    @Test fun keepsFractionalPositionAcrossBuffersAndDownmixesStereo() {
        val audio = FileSamples(44_100, 2)
        repeat(100) { audio.feed(pcm(441, 2)) }
        val result = audio.finish().single()
        assertEquals(32_000, result.size)
        assertEquals(1024, ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
        val slow = FileSamples(8000, 1)
        slow.feed(pcm(16))
        assertEquals(64, slow.finish().single().size)
    }

    @Test fun rejectsEmptyMisalignedAndOverlongInputBeforeUpload() {
        assertThrows(IllegalArgumentException::class.java) { FileSamples(48_000, 6) }
        assertThrows(IllegalArgumentException::class.java) { FileSamples(16_000, 2).feed(pcm(1)) }
        val silent = FileSamples(16_000, 1)
        silent.feed(pcm(100, level = 0))
        assertEquals(R.string.voice_no_speech, assertThrows(VoiceFailure::class.java) { silent.finish() }.resource)
        val long = FileSamples(16_000, 1)
        val minute = pcm(60 * 16_000)
        repeat(MAX_FILE_MINUTES) { long.feed(minute) }
        assertEquals(R.string.file_voice_limit, assertThrows(VoiceFailure::class.java) { long.feed(pcm(1)) }.resource)
    }

    @Test fun splitsAtOneMinuteSendsWavInOrderAndNeverReturnsPartialFailures() = runBlocking {
        val data = FileSamples(16_000, 1)
        data.feed(pcm(60 * 16_000 + 1))
        val parts = data.finish()
        assertEquals(listOf(MAX_VOICE_PCM_BYTES, 2), parts.map { it.size })
        val progress = mutableListOf<Int>()
        val result = transcribeParts(parts, { progress.add(it) }) { wav ->
            assertEquals("RIFF", String(wav, 0, 4))
            assertEquals(parts[progress.last() - 1].size + 44, wav.size)
            "part" + progress.last()
        }
        assertEquals(listOf(1, 2), progress)
        assertEquals("part1\npart2", result)
        val failure = runCatching { transcribeParts(parts, {}) { if (it.size == 46) "" else "first" } }.exceptionOrNull()
        assertEquals(R.string.voice_no_speech, (failure as VoiceFailure).resource)
    }

    @Test fun cancellationStopsFurtherRequests() = runBlocking {
        var requests = 0
        val job = launch {
            transcribeParts(List(3) { byteArrayOf(0, 2) }, {}) {
                requests++
                currentCoroutineContext().cancel()
                "completed"
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, requests)
    }

    @Test fun onlyConfiguredFileProfilesCanBeUsedAndEditsInvalidateConfirmation() {
        val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = OpenAiVoiceConfigStore(temp.newFolder(), AesGcmSecretCipher("input-test") { secret })
        store.refresh()
        assertTrue(store.state.value.fileInputs().isEmpty())
        val input = VoiceService.INPUT
        val qwen = defaultInputConfig(VoiceEngineMode.QWEN_FLASH).copy(reviewTranscript = true)
        store.save(input, qwen, "test-qwen")
        store.save(input, defaultInputConfig(VoiceEngineMode.QWEN_REALTIME), "test-realtime")
        val profile = store.state.value.fileInputs().single()
        assertEquals(qwen, profile.config)
        assertEquals("test-qwen", store.fileCredentials(profile).token())
        assertThrows(VoiceFailure::class.java) { store.fileCredentials(store.state.value.input) }
        assertThrows(VoiceFailure::class.java) { store.fileCredentials(profile.copy(config = qwen.copy(baseUrl = "https://other.example"))) }
        store.save(input, qwen, "updated")
        assertThrows(VoiceFailure::class.java) { store.fileCredentials(profile) }
    }

    @Test fun proofreadChecksNumbersLengthAndQuotedInput() {
        val original = "周三 14 点开会"
        assertEquals("周三 14 点开会。", checkedCorrection(original, " 周三 14 点开会。 "))
        for (bad in listOf("", "周三 15 点开会。", "这是一段很长的回答".repeat(8) + "14")) {
            assertThrows(VoiceFailure::class.java) { checkedCorrection(original, bad) }
        }
        assertTrue(correctionRequest("hi\nthere").endsWith(org.json.JSONObject.quote("hi\nthere")))
    }
}
