package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

internal val VoiceEngineMode.realtime get() = this == VoiceEngineMode.QWEN_REALTIME || this == VoiceEngineMode.DOUBAO_REALTIME

internal fun liveVoiceRequest(auth: VoiceCredentials): Request {
    val config = auth.config.normalized()
    require(config.asrEngine.realtime)
    val endpoint = config.baseUrl.toHttpUrl().newBuilder()
    val builder = Request.Builder()
    val token = auth.token()
    if (config.asrEngine == VoiceEngineMode.QWEN_REALTIME) {
        endpoint.addPathSegments("api-ws/v1/realtime").addQueryParameter("model", config.asrModel)
        if (token.isNotEmpty()) builder.header("Authorization", "Bearer $token")
    } else {
        endpoint.addPathSegments("api/v3/sauc/bigmodel_async")
        builder.header("X-Api-Resource-Id", config.asrModel).header("X-Api-Connect-Id", UUID.randomUUID().toString())
        if (token.isNotEmpty()) builder.header("X-Api-Key", token)
    }
    return builder.url(endpoint.build()).build()
}

internal class LiveSpeechProtocol(private val config: OpenAiVoiceConfig) {
    private val qwen = config.asrEngine == VoiceEngineMode.QWEN_REALTIME
    private val sentences = linkedMapOf<String, Pair<String, Boolean>>()
    private var doubaoText = ""
    var ready = !qwen
        private set
    var finished = false
        private set
    private fun event(name: String) = JSONObject().put("type", name).put("event_id", UUID.randomUUID().toString())

    fun initialize(): Any = if (qwen) {
        val session = JSONObject().put("input_audio_format", "pcm").put("sample_rate", VOICE_SAMPLE_RATE)
            .put("input_audio_transcription", JSONObject().apply {
                if (config.asrLanguage.isNotBlank()) put("language", config.asrLanguage)
            }).put("turn_detection", JSONObject().put("type", "server_vad").put("threshold", 0.2)
                .put("silence_duration_ms", 800))
        event("session.update").put("session", session).toString()
    } else {
        val body = JSONObject().put("user", JSONObject().put("uid", UUID.randomUUID().toString()))
            .put("audio", JSONObject().put("format", "pcm").put("codec", "raw")
                .put("rate", VOICE_SAMPLE_RATE).put("bits", 16).put("channel", 1))
            .put("request", JSONObject().put("model_name", "bigmodel").put("result_type", "full")
                .put("enable_nonstream", true).put("enable_itn", true).put("enable_punc", true))
        pack(0x10, 0x11, body.toString().toByteArray())
    }

    fun audio(pcm: ByteArray, last: Boolean): Any {
        require(pcm.size in 2..32_000 && pcm.size % 2 == 0)
        return if (qwen) event("input_audio_buffer.append").put("audio", Base64.getEncoder().encodeToString(pcm)).toString()
        else pack(if (last) 0x22 else 0x20, 1, pcm)
    }
    fun finish(): String? = if (qwen) event("session.finish").toString() else null
    fun result(): String = if (!qwen) doubaoText.trim() else sentences.values.filter { it.second }.joinToString("") { it.first }.trim()

    fun accept(frame: Any): String? {
        check(!finished)
        if (!qwen) {
            val (response, last) = unpack(frame as ByteString)
            finished = last
            val result = response.optJSONObject("result") ?: return null
            if (!result.has("text") || result.isNull("text")) return null
            doubaoText = result.getString("text").also { require(it.length <= 32_000) }
            return doubaoText
        }
        val message = JSONObject(frame as String)
        val id = message.optString("item_id")
        when (message.getString("type")) {
            "session.updated" -> ready = true
            "session.finished" -> finished = true
            "error", "conversation.item.input_audio_transcription.failed" -> throw VoiceFailure(R.string.voice_recognition_failed)
            "conversation.item.input_audio_transcription.text", "conversation.item.input_audio_transcription.completed" -> {
                require(ready && id.isNotBlank() && id.length <= 512)
                if (sentences[id]?.second == true) return null
                val final = message.getString("type").endsWith(".completed")
                val text = if (final) message.getString("transcript") else message.optString("text") + message.optString("stash")
                sentences[id] = text to final
                require(sentences.size <= 512 && sentences.values.sumOf { it.first.length } <= 32_000)
                return sentences.values.joinToString("") { it.first }
            }
        }
        return null
    }

    private fun pack(kind: Int, codec: Int, bytes: ByteArray): ByteString {
        val stream = ByteArrayOutputStream()
        GZIPOutputStream(stream).use { it.write(bytes) }
        return ByteBuffer.allocate(8 + stream.size()).put(0x11).put(kind.toByte()).put(codec.toByte())
            .put(0).putInt(stream.size()).put(stream.toByteArray()).array().toByteString()
    }

    private fun unpack(frame: ByteString): Pair<JSONObject, Boolean> {
        require(frame.size in 8..MAX_EVENT)
        val input = frame.asByteBuffer().order(java.nio.ByteOrder.BIG_ENDIAN)
        val version = input.get().toInt() and 255
        val kind = input.get().toInt() and 255
        val codec = input.get().toInt() and 255
        val offset = (version and 15) * 4
        require((version shr 4) == 1 && offset in 4..(frame.size - 4) && kind in 0x90..0x93 && codec in 16..17)
        input.position(offset)
        if (kind and 1 != 0) input.int
        val size = input.int
        require(size == input.remaining())
        val raw = ByteArray(size).also { input.get(it) }
        val json = if (codec == 16) raw else GZIPInputStream(raw.inputStream()).use { zip ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = zip.read(buffer)
                if (n == -1) break
                require(output.size() + n <= MAX_EVENT)
                output.write(buffer, 0, n)
            }
            output.toByteArray()
        }
        return JSONObject(json.toString(Charsets.UTF_8)) to (kind and 2 != 0)
    }
    companion object { const val MAX_EVENT = 256 * 1024 }
}
