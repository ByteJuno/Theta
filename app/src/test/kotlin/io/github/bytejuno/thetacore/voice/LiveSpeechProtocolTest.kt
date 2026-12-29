package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.nio.ByteBuffer
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveSpeechProtocolTest {
    private val qwen = defaultInputConfig(VoiceEngineMode.QWEN_REALTIME)
    private val doubao = defaultInputConfig(VoiceEngineMode.DOUBAO_REALTIME)
    private val pcm = byteArrayOf(0, 4, 0, 8)

    @Test fun selectedEngineOwnsItsEndpointAndAuthentication() {
        val first = liveVoiceRequest(VoiceCredentials(qwen, "test-a"))
        assertEquals("/api-ws/v1/realtime", first.url.encodedPath)
        assertEquals(qwen.asrModel, first.url.queryParameter("model"))
        assertEquals("Bearer test-a", first.header("Authorization"))
        assertNull(first.header("X-Api-Key"))
        val other = liveVoiceRequest(VoiceCredentials(doubao, "test-b"))
        assertEquals("/api/v3/sauc/bigmodel_async", other.url.encodedPath)
        assertEquals(doubao.asrModel, other.header("X-Api-Resource-Id"))
        assertEquals("test-b", other.header("X-Api-Key"))
        assertNull(other.header("Authorization"))
        assertThrows(VoiceFailure::class.java) { liveVoiceRequest(VoiceCredentials(doubao, "")) }
        assertThrows(VoiceFailure::class.java) { qwen.copy(baseUrl = "http://example.org").normalized() }
    }

    @Test fun pendingWordsAreReplacedAndOnlyCompletedUtterancesAreCommitted() {
        val protocol = LiveSpeechProtocol(qwen.copy(asrLanguage = "zh"))
        val session = JSONObject(protocol.initialize() as String).getJSONObject("session")
        assertEquals(16000, session.getInt("sample_rate"))
        assertEquals("zh", session.getJSONObject("input_audio_transcription").getString("language"))
        assertFalse(protocol.ready)
        protocol.accept("""{"type":"session.updated"}""")
        fun add(id: String, text: String, done: Boolean = false): String? {
            val type = "conversation.item.input_audio_transcription." + if (done) "completed" else "text"
            return protocol.accept(JSONObject().put("type", type).put("item_id", id)
                .put(if (done) "transcript" else "text", text).put("stash", "…").toString())
        }
        assertEquals("今…", add("one", "今"))
        assertEquals("今天…", add("one", "今天"))
        assertEquals("今天。", add("one", "今天。", true))
        assertNull(add("one", "迟到"))
        assertEquals("今天。明天…", add("two", "明天"))
        assertEquals("今天。", protocol.result())
        assertEquals("今天。明天。", add("two", "明天。", true))
        assertEquals("session.finish", JSONObject(protocol.finish()!!).getString("type"))
        protocol.accept("""{"type":"session.finished"}""")
        assertEquals("今天。明天。", protocol.result())
        assertThrows(IllegalStateException::class.java) { add("two", "late", true) }
    }

    private fun response(text: String, gzip: Boolean, final: Boolean): ByteString {
        val body = JSONObject().put("result", JSONObject().put("text", text)).toString().toByteArray()
        val bytes = if (!gzip) body else ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(body) }
        }.toByteArray()
        return ByteBuffer.allocate(12 + bytes.size).put(0x11).put(if (final) 0x93.toByte() else 0x91.toByte())
            .put(if (gzip) 0x11 else 0x10).put(0).putInt(if (final) -2 else 1).putInt(bytes.size)
            .put(bytes).array().toByteString()
    }

    @Test fun doubaoChecksPacketLengthsAndBoundsInflation() {
        val wire = LiveSpeechProtocol(doubao)
        assertEquals(0x10.toByte(), (wire.initialize() as ByteString)[1])
        assertEquals(0x20.toByte(), (wire.audio(pcm, false) as ByteString)[1])
        assertEquals(0x22.toByte(), (wire.audio(pcm, true) as ByteString)[1])
        assertThrows(IllegalArgumentException::class.java) { wire.accept(ByteString.EMPTY) }
        assertThrows(IllegalArgumentException::class.java) { wire.accept(response("x", false, false).substring(0, 12)) }
        assertThrows(IllegalArgumentException::class.java) { wire.accept(response("x".repeat(270000), true, false)) }
        assertEquals("part", wire.accept(response("part", false, false)))
        assertFalse(wire.finished)
        assertEquals("complete", wire.accept(response("complete", true, true)))
        assertTrue(wire.finished)
        assertEquals("complete", wire.result())
    }

    private class FakeSocket(private val target: Request, private val listener: WebSocketListener, val drop: Boolean) : WebSocket {
        var frameCount = 0
        val cancelled = CompletableDeferred<Unit>()
        var onUpdate: String = "session.updated"
        var waitAfterFinal = false
        override fun request() = target
        override fun queueSize() = 0L
        override fun send(text: String): Boolean {
            when (JSONObject(text).getString("type")) {
                "session.update" -> listener.onMessage(this, JSONObject().put("type", onUpdate).toString())
                "input_audio_buffer.append" -> {
                    frameCount++
                    listener.onMessage(this, """{"type":"conversation.item.input_audio_transcription.text","item_id":"i","text":"part"}""")
                }
                "session.finish" -> if (drop) listener.onClosed(this, 1001, "") else {
                    listener.onMessage(this, """{"type":"conversation.item.input_audio_transcription.completed","item_id":"i","transcript":"final"}""")
                    listener.onMessage(this, """{"type":"session.finished"}""")
                    if (waitAfterFinal) Thread.sleep(120)
                }
            }
            return true
        }
        override fun send(bytes: ByteString) = false
        override fun close(code: Int, reason: String?) = true
        override fun cancel() { cancelled.complete(Unit) }
    }

    @Test fun audioStreamsAndDisconnectNeverCommitsPartialText() = runBlocking {
        for (drop in listOf(true, false)) {
            val output = CompletableDeferred<Pair<String?, Int?>>()
            val previews = mutableListOf<String>()
            lateinit var socket: FakeSocket
            val backend = LiveDictation({ VoiceCredentials(qwen, "test") }, connect = { request, listener ->
                socket = FakeSocket(request, listener, drop).apply { waitAfterFinal = true }
                listener.onOpen(socket, Response.Builder().request(request).code(101).message("ok")
                    .protocol(Protocol.HTTP_1_1).build())
                socket
            }, microphone = { stream -> object : AudioCaptureSession {
                override fun record(): ByteArray { stream(pcm); stream(pcm); return pcm + pcm }
                override fun stop() = Unit
                override fun close() = Unit
            } }, callback = Dispatchers.Default)
            try {
                backend.start({ previews.add(it) }) { text, error -> output.complete(text to error) }
                val (text, error) = withTimeout(5_000) { output.await() }
                assertEquals(2, socket.frameCount)
                assertTrue(previews.contains("part"))
                if (drop) { assertNull(text); assertNotNull(error) }
                else { assertEquals("final", text); assertNull(error) }
            } finally { backend.close() }
        }
    }

    @Test fun cancellationAndStopDuringRecordingHaveDifferentOutcomes() = runBlocking {
        for (cancel in listOf(true, false)) {
            val started = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            val gate = CountDownLatch(1)
            val output = CompletableDeferred<Pair<String?, Int?>>()
            lateinit var socket: FakeSocket
            val backend = LiveDictation({ VoiceCredentials(qwen, "test") }, connect = { request, listener ->
                socket = FakeSocket(request, listener, false)
                listener.onOpen(socket, Response.Builder().request(request).code(101).message("ok")
                    .protocol(Protocol.HTTP_1_1).build())
                socket
            }, microphone = { stream -> object : AudioCaptureSession {
                override fun record(): ByteArray {
                    stream(pcm)
                    started.complete(Unit)
                    check(gate.await(5, TimeUnit.SECONDS))
                    return pcm
                }
                override fun stop() = gate.countDown()
                override fun close() { closed.complete(Unit) }
            } }, callback = Dispatchers.Default)
            try {
                backend.start({ }) { text, error -> output.complete(text to error) }
                withTimeout(5_000) {
                    started.await()
                    if (cancel) backend.close() else backend.stop()
                    closed.await()
                    if (cancel) {
                        socket.cancelled.await()
                        assertFalse(output.isCompleted)
                    } else assertEquals("final" to null, output.await())
                }
            } finally { backend.close() }
        }
    }

    @Test fun earlyFinishBadHandshakeAndEmptyInputNeverCommit() = runBlocking {
        for (event in listOf("session.finished", "error", "session.updated")) {
            val output = CompletableDeferred<Pair<String?, Int?>>()
            lateinit var socket: FakeSocket
            val backend = LiveDictation({ VoiceCredentials(qwen, "test") }, connect = { request, listener ->
                socket = FakeSocket(request, listener, false).apply { onUpdate = event }
                listener.onOpen(socket, Response.Builder().request(request).code(101).message("ok")
                    .protocol(Protocol.HTTP_1_1).build())
                socket
            }, microphone = { stream -> object : AudioCaptureSession {
                override fun record(): ByteArray = if (event == "session.updated") ByteArray(0) else pcm.also(stream)
                override fun stop() = Unit
                override fun close() = Unit
            } }, callback = Dispatchers.Default)
            try {
                backend.start({ }) { text, error -> output.complete(text to error) }
                val (text, error) = withTimeout(5_000) { output.await() }
                assertNull(text)
                assertEquals(if (event == "session.updated") R.string.voice_no_speech else R.string.voice_recognition_failed, error)
                assertTrue(socket.cancelled.isCompleted)
            } finally { backend.close() }
        }
    }

    @Test fun pauseDurationsUseAudioTimeAndNeverAcceptDisabledValues() {
        for (ms in listOf(1000, 1500, 2000, 3000)) {
            val pause = SpeechPauseDetector(ms)
            assertFalse(pause.accept(ShortArray(3200) { 650 }, 3200))
            val samples = ms * VOICE_SAMPLE_RATE / 1000
            assertFalse(pause.accept(ShortArray(samples), samples - 1))
            assertTrue(pause.accept(shortArrayOf(0), 1))
        }
        for (invalid in listOf(-1, 0, 500, 9999)) {
            assertThrows(IllegalArgumentException::class.java) { SpeechPauseDetector(invalid) }
        }
    }

    @Test fun silenceEndsOnlyAfterSpeechAndResetsWhenVoiceResumes() {
        val pause = SpeechPauseDetector()
        fun push(level: Short) = pause.accept(ShortArray(1600) { level }, 1600)
        repeat(20) { assertFalse(push(0)) }
        assertFalse(push(1200))
        repeat(20) { assertFalse(push(15)) }
        repeat(3) { assertFalse(push(1200)) }
        repeat(14) { assertFalse(push(0)) }
        assertFalse(push(1200))
        repeat(14) { assertFalse(push(0)) }
        assertTrue(push(0))
    }
}
