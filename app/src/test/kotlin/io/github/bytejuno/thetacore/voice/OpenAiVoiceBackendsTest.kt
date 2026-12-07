package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenAiVoiceBackendsTest {
    @get:Rule val temp = TemporaryFolder()

    private class Capture(private val pcm: ByteArray) : AudioCaptureSession {
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        @Volatile var closed = false
        override fun record(): ByteArray {
            started.countDown()
            check(stopped.await(5, TimeUnit.SECONDS))
            return pcm
        }
        override fun stop() { stopped.countDown() }
        override fun close() { closed = true; stop() }
    }

    private fun auth(server: MockWebServer) = VoiceCredentials(
        OpenAiVoiceConfig(baseUrl = server.url("/v1").toString(), noAuth = true), "")

    @Test fun stoppingCaptureUploadsOnceAndReturnsFinalTranscript() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("{\"text\":\"hello\"}").build())
            val capture = Capture(byteArrayOf(0, 1, 0, 2))
            val result = CompletableDeferred<Pair<String?, Int?>>()
            val backend = OpenAiDictationBackend({ auth(server) }, capture, dispatcher = Dispatchers.Unconfined)
            try {
                backend.start({ fail() }) { text, error -> result.complete(text to error) }
                assertTrue(capture.started.await(5, TimeUnit.SECONDS))
                backend.stop()
                backend.stop()
                assertEquals("hello" to null, withTimeout(5000) { result.await() })
                assertTrue(capture.closed)
                assertEquals(1, server.requestCount)
            } finally { backend.close() }
        }
    }

    @Test fun emptyAndSilentAudioNeverUploadAndReportNoSpeech() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            for (pcm in listOf(byteArrayOf(), ByteArray(320))) {
                val capture = Capture(pcm)
                val result = CompletableDeferred<Int?>()
                val backend = OpenAiDictationBackend({ auth(server) }, capture, dispatcher = Dispatchers.Unconfined)
                try {
                    backend.start({ }) { _, error -> result.complete(error) }
                    assertTrue(capture.started.await(5, TimeUnit.SECONDS))
                    backend.stop()
                    assertEquals(R.string.voice_no_speech, withTimeout(5000) { result.await() })
                    assertTrue(capture.closed)
                } finally { backend.close() }
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun closeReleasesRecordingAndSuppressesLateTranscript() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val capture = Capture(byteArrayOf(0, 1))
            val result = CompletableDeferred<Unit>()
            val backend = OpenAiDictationBackend({ auth(server) }, capture, dispatcher = Dispatchers.Unconfined)
            backend.start({ }) { _, _ -> result.complete(Unit) }
            assertTrue(capture.started.await(5, TimeUnit.SECONDS))
            backend.close()
            assertTrue(capture.closed)
            assertNull(withTimeoutOrNull(150) { result.await() })
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun missingKeyAndRemoteFailureAreReportedWithoutChangingDraft() = runBlocking {
        val missing = CompletableDeferred<Int?>()
        val capture = Capture(byteArrayOf(0, 1))
        val backend = OpenAiDictationBackend({ VoiceCredentials(OpenAiVoiceConfig(), "") }, capture,
            dispatcher = Dispatchers.Unconfined)
        backend.start({ }) { _, error -> missing.complete(error) }
        assertEquals(R.string.voice_key_required, withTimeout(5000) { missing.await() })
        assertEquals(1L, capture.started.count)
        backend.close()
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(500).build())
            val source = Capture(byteArrayOf(0, 1))
            val result = CompletableDeferred<Int?>()
            val remote = OpenAiDictationBackend({ auth(server) }, source, dispatcher = Dispatchers.Unconfined)
            try {
                remote.start({ }) { text, error -> assertNull(text); result.complete(error) }
                assertTrue(source.started.await(5, TimeUnit.SECONDS))
                remote.stop()
                assertEquals(R.string.voice_remote_failed, withTimeout(5000) { result.await() })
            } finally { remote.close() }
        }
    }

    @Test fun closeDuringTranscriptionCancelsHttpAndSuppressesCallback() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cancelled = CountDownLatch(1)
            val http = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun canceled(call: Call) { cancelled.countDown() }
            }).build()
            val capture = Capture(byteArrayOf(0, 1))
            val result = CompletableDeferred<Unit>()
            val backend = OpenAiDictationBackend({ auth(server) }, capture, OpenAiVoiceClient(http), Dispatchers.Unconfined)
            try {
                server.enqueue(MockResponse.Builder().body("{\"text\":\"late\"}").headersDelay(2, TimeUnit.SECONDS).build())
                backend.start({ }) { _, _ -> result.complete(Unit) }
                assertTrue(capture.started.await(5, TimeUnit.SECONDS))
                backend.stop()
                assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
                backend.close()
                assertTrue(cancelled.await(2, TimeUnit.SECONDS))
                assertNull(withTimeoutOrNull(150) { result.await() })
                assertTrue(capture.closed)
            } finally {
                backend.close()
                http.connectionPool.evictAll()
                http.dispatcher.executorService.shutdownNow()
            }
        }
    }

    @Test fun replyReaderPreservesRemoteErrorAndAllowsRetry() {
        val reader = ReplyReader { object : SpeechOutput {
            override val error = R.string.voice_key_required
            override fun speak(text: String, rate: Float, finished: (Boolean) -> Unit) = finished(false)
            override fun close() = Unit
        } }
        reader.toggle(Any(), "hello", 1f)
        assertTrue(reader.failed)
        assertEquals(R.string.voice_key_required, reader.error)
        assertNull(reader.current)
        reader.close()
        assertFalse(reader.failed)
        assertNull(reader.error)
    }

    private class Player : VoiceAudioPlayer {
        val playing = CompletableDeferred<File>()
        val completion = CompletableDeferred<Boolean>()
        var stops = 0
        override suspend fun play(file: File): Boolean {
            assertTrue(file.exists())
            assertEquals("mp3 audio", file.readText())
            playing.complete(file)
            return completion.await()
        }
        override fun stop() { stops++ }
    }

    @Test fun playbackCompletionFailureAndStopAlwaysDeletePrivateAudio() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            for (outcome in listOf(true, false, null)) {
                server.enqueue(MockResponse.Builder().body("mp3 audio").build())
                val directory = temp.newFolder()
                val player = Player()
                val result = CompletableDeferred<Boolean>()
                val output = OpenAiSpeechOutput({ auth(server) }, directory, player, dispatcher = Dispatchers.Unconfined)
                try {
                    output.speak("hello", 1.5f) { result.complete(it) }
                    val file = withTimeout(5000) { player.playing.await() }
                    if (outcome == null) {
                        output.stop()
                        assertNull(withTimeoutOrNull(150) { result.await() })
                    } else {
                        player.completion.complete(outcome)
                        assertEquals(outcome, withTimeout(5000) { result.await() })
                    }
                    assertFalse(file.exists())
                    assertEquals(0, directory.listFiles()!!.size)
                    assertTrue(player.stops > 0)
                } finally { output.close() }
            }
        }
    }

    @Test fun stopDuringDownloadNeverStartsPlayerOrLeavesFiles() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("mp3 audio").headersDelay(2, TimeUnit.SECONDS).build())
            val directory = temp.newFolder()
            val player = Player()
            val result = CompletableDeferred<Boolean>()
            val output = OpenAiSpeechOutput({ auth(server) }, directory, player, dispatcher = Dispatchers.Unconfined)
            output.speak("hello", 1f) { result.complete(it) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            output.close()
            assertNull(withTimeoutOrNull(150) { result.await() })
            assertFalse(player.playing.isCompleted)
            assertEquals(0, directory.listFiles()!!.size)
        }
    }

    @Test fun emptyAudioAndDownloadFailureNeverStartPlayback() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            for (response in listOf(MockResponse.Builder().body("").build(), MockResponse.Builder().code(503).build())) {
                server.enqueue(response)
                val player = Player()
                val directory = temp.newFolder()
                val result = CompletableDeferred<Boolean>()
                val output = OpenAiSpeechOutput({ auth(server) }, directory, player, dispatcher = Dispatchers.Unconfined)
                try {
                    output.speak("hello", 1f) { result.complete(it) }
                    assertFalse(withTimeout(5000) { result.await() })
                    assertFalse(player.playing.isCompleted)
                    assertEquals(0, directory.listFiles()!!.size)
                } finally { output.close() }
            }
        }
    }
}
