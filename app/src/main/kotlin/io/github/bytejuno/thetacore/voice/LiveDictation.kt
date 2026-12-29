package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.transport.SharedHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.*
import okio.ByteString

internal fun remoteDictation(config: OpenAiVoiceConfig, credentials: () -> VoiceCredentials): DictationBackend =
    if (config.asrEngine.realtime) LiveDictation(credentials, microphone = { AndroidAudioCaptureSession(it, config.stopOnSilence) })
    else OpenAiDictationBackend(credentials, AndroidAudioCaptureSession(stopOnSilence = config.stopOnSilence))

private data class Received(val frame: Any, val afterFinishRequest: Boolean)

internal class LiveDictation(
    private val credentials: () -> VoiceCredentials,
    private val connect: (Request, WebSocketListener) -> WebSocket = { request, listener ->
        SharedHttpClient.instance.newBuilder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(10, TimeUnit.SECONDS).build().newWebSocket(request, listener)
    },
    private val microphone: ((ByteArray) -> Unit) -> AudioCaptureSession = { AndroidAudioCaptureSession(it) },
    private val callback: CoroutineDispatcher = Dispatchers.Main.immediate,
) : DictationBackend {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // A 2048-sample read spans 128 ms. Cover the full 12 second handshake.
    private val frames = Channel<ByteArray>(128)
    private val input = microphone { check(frames.trySend(it).isSuccess) }
    private var job: Job? = null

    override fun start(partial: (String) -> Unit, finish: (String?, Int?) -> Unit) {
        check(job == null)
        job = scope.launch {
            var error: Int? = null
            val text = try {
                withTimeout(90_000) { run(controls = { withContext(callback) { partial(it) } }) }
                    .also { if (it.isBlank()) error = R.string.voice_no_speech }
            } catch (_: TimeoutCancellationException) { error = R.string.voice_recognition_failed; null }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: VoiceFailure) { error = failure.resource; null }
            catch (_: SecurityException) { error = R.string.voice_permission; null }
            catch (_: Exception) { error = R.string.voice_recognition_failed; null }
            finally { input.close() }
            withContext(callback) { finish(text, error) }
        }
    }

    private suspend fun run(controls: suspend (String) -> Unit): String = coroutineScope {
        val auth = credentials()
        val request = liveVoiceRequest(auth)
        val protocol = LiveSpeechProtocol(auth.config)
        val events = Channel<Received>(32)
        val finishing = AtomicBoolean(false)
        var closed = false
        suspend fun receive(): String? {
            val event = events.receive()
            val preview = protocol.accept(event.frame)
            check(!protocol.finished || event.afterFinishRequest)
            return preview
        }
        val opened = CompletableDeferred<Unit>()
        val socket = connect(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = end()
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = end()
            private fun end() {
                opened.completeExceptionally(VoiceFailure(R.string.voice_recognition_failed))
                events.close()
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size > LiveSpeechProtocol.MAX_EVENT || !events.trySend(Received(bytes, finishing.get())).isSuccess) end()
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > LiveSpeechProtocol.MAX_EVENT || !events.trySend(Received(text, finishing.get())).isSuccess) end()
            }
        })
        suspend fun send(value: Any, final: Boolean = false) {
            withTimeoutOrNull(5_000) { while (socket.queueSize() > 256 * 1024) delay(25) }
                ?: throw VoiceFailure(R.string.voice_recognition_failed)
            ensureActive()
            if (final) finishing.set(true)
            check(if (value is String) socket.send(value) else socket.send(value as ByteString))
        }
        // Capture while connecting so the first syllables survive the handshake. Fail on overload.
        val recording = launch {
            try {
                val pcm = input.record()
                if (pcm.isEmpty() || !hasVoiceSamples(pcm)) throw VoiceFailure(R.string.voice_no_speech)
                frames.close()
            } catch (failure: Throwable) {
                frames.close(failure)
                throw failure
            }
        }
        try {
            withTimeout(12_000) {
                opened.await()
                send(protocol.initialize())
                while (!protocol.ready) receive()
            }
            val sent = CompletableDeferred<Unit>()
            val sender = launch {
                var tail: ByteArray? = null
                for (pcm in frames) {
                    tail?.let { send(protocol.audio(it, false)) }
                    tail = pcm
                }
                val finish = protocol.finish()
                send(protocol.audio(requireNotNull(tail), true), final = finish == null)
                if (finish != null) send(finish, final = true)
                sent.complete(Unit)
            }
            val deadline = launch {
                sent.await()
                delay(12_000)
                events.close()
            }
            try {
                while (!protocol.finished) {
                    val preview = receive()
                    if (preview != null) controls(preview)
                }
                // A reply can arrive before send() returns to the sender coroutine.
                sent.await()
                closed = socket.close(1000, null)
                protocol.result()
            } finally {
                deadline.cancel()
                sender.cancel()
            }
        } finally {
            input.stop()
            recording.cancel()
            frames.cancel()
            events.cancel()
            if (!closed) socket.cancel()
        }
    }

    override val endedOnPause get() = input.endedOnPause
    override fun useAssistantPause(ms: Int) = input.useAssistantPause(ms)
    override fun stop() = input.stop()
    override fun close() {
        scope.cancel()
        input.stop()
    }
}
