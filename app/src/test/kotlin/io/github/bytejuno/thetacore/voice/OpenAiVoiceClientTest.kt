package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OpenAiVoiceClientTest {
    @Test fun wavHasExactPcmHeaderAndLittleEndianSizes() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val wav = pcmToWav(pcm)
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(48, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(40, header.getInt(4))
        assertEquals("WAVEfmt ", String(wav, 8, 8, Charsets.US_ASCII))
        assertEquals(16, header.getInt(16))
        assertEquals(1, header.getShort(20).toInt())
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(16000, header.getInt(24))
        assertEquals(32000, header.getInt(28))
        assertEquals(2, header.getShort(32).toInt())
        assertEquals(16, header.getShort(34).toInt())
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(4, header.getInt(40))
        assertArrayEquals(pcm, wav.copyOfRange(44, 48))
        assertEquals(44, pcmToWav(byteArrayOf()).size)
        assertThrows(IllegalArgumentException::class.java) { pcmToWav(byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { pcmToWav(ByteArray(MAX_VOICE_PCM_BYTES + 2)) }
        assertFalse(hasVoiceSamples(ByteArray(100)))
        assertTrue(hasVoiceSamples(byteArrayOf(0, 1)))
    }

    private fun auth(server: MockWebServer, language: String = "zh", noAuth: Boolean = false) =
        VoiceCredentials(OpenAiVoiceConfig(baseUrl = server.url("/v1///").toString(), asrLanguage = language, noAuth = noAuth), "voice-secret")

    @Test fun transcriptionMultipartContainsWavModelLanguageAndToken() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("{\"text\":\" 你好 \"}").build())
            assertEquals("你好", OpenAiVoiceClient().transcribe(auth(server), pcmToWav(byteArrayOf(0, 1))))
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/v1/audio/transcriptions", request.url.encodedPath)
            assertEquals("Bearer voice-secret", request.headers["Authorization"])
            assertTrue(request.headers["Content-Type"]!!.startsWith("multipart/form-data; boundary="))
            val body = request.body!!.utf8()
            listOf("name=\"file\"; filename=\"audio.wav\"", "Content-Type: audio/wav", "RIFF", "WAVEfmt ",
                "name=\"model\"\r\n\r\nwhisper-1", "name=\"language\"\r\n\r\nzh",
                "name=\"response_format\"\r\n\r\njson").forEach { assertTrue(it, body.contains(it)) }
        }
    }

    @Test fun textResponseAndOptionalLanguageAndAuthentication() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/plain; charset=utf-8").body(" words \n").build())
            assertEquals("words", OpenAiVoiceClient().transcribe(auth(server, "", true), pcmToWav(byteArrayOf(0, 1))))
            val request = server.takeRequest()
            assertNull(request.headers["Authorization"])
            assertFalse(request.body!!.utf8().contains("name=\"language\""))
        }
    }

    @Test fun speechJsonAndSpeedLimitsReturnBinaryAudio() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val audio = byteArrayOf(0, -1, 44, 55)
            for ((rate, expected) in listOf(1.5f to 1.5, 0.1f to 0.25, 8f to 4.0)) {
                server.enqueue(MockResponse.Builder().body(Buffer().write(audio)).build())
                assertArrayEquals(audio, OpenAiVoiceClient().speech(auth(server), "Hello", rate))
                val request = server.takeRequest()
                assertEquals("POST", request.method)
                assertEquals("/v1/audio/speech", request.url.encodedPath)
                assertEquals("Bearer voice-secret", request.headers["Authorization"])
                val json = JSONObject(request.body!!.utf8())
                assertEquals("tts-1", json.getString("model"))
                assertEquals("Hello", json.getString("input"))
                assertEquals("alloy", json.getString("voice"))
                assertEquals("mp3", json.getString("response_format"))
                assertEquals(expected, json.getDouble("speed"), 0.0)
            }
        }
    }

    @Test fun errorsAreSanitizedAndEmptyOrMalformedResponsesFail() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            for ((code, expected) in listOf(401 to R.string.voice_auth_failed, 503 to R.string.voice_remote_failed)) {
                server.enqueue(MockResponse.Builder().code(code).body("voice-secret internal detail").build())
                val error = try { OpenAiVoiceClient().speech(auth(server), "Hello", 1f); error("Expected failure") }
                    catch (e: VoiceFailure) { e }
                assertEquals(expected, error.resource)
                assertFalse(error.toString().contains("voice-secret"))
                assertNull(error.cause)
            }
            server.enqueue(MockResponse.Builder().body("").build())
            try { OpenAiVoiceClient().speech(auth(server), "Hello", 1f); fail() } catch (_: VoiceFailure) { }
            server.enqueue(MockResponse.Builder().body("{\"text\":42}").build())
            try { OpenAiVoiceClient().transcribe(auth(server), pcmToWav(byteArrayOf())); fail() } catch (_: VoiceFailure) { }
        }
    }

    @Test fun cancellingCoroutineImmediatelyCancelsTheHttpCall() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cancelled = CountDownLatch(1)
            val http = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun canceled(call: Call) { cancelled.countDown() }
            }).build()
            try {
                server.enqueue(MockResponse.Builder().body("audio").headersDelay(2, TimeUnit.SECONDS).build())
                val task = launch(Dispatchers.IO) { OpenAiVoiceClient(http).speech(auth(server), "Hello", 1f) }
                assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
                task.cancelAndJoin()
                assertTrue(cancelled.await(2, TimeUnit.SECONDS))
            } finally { http.connectionPool.evictAll(); http.dispatcher.executorService.shutdownNow() }
        }
    }

    @Test fun chunksAreBoundedAndNeverSplitASurrogatePair() {
        val chunks = speechChunks("a".repeat(3999) + "😀" + "b".repeat(7000)).toList()
        assertEquals(listOf(3999, 4000, 3002), chunks.map { it.length })
        assertFalse(chunks.any { it.last().isHighSurrogate() || it.first().isLowSurrogate() })
        assertEquals(32000, speechChunks("a".repeat(100000)).sumOf { it.length })
    }
}
