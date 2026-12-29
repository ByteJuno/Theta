package io.github.bytejuno.thetacore.voice

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.util.Base64
import java.util.UUID
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject

internal val VoiceEngineMode.pcmReading: Boolean
    get() = when (this) {
        VoiceEngineMode.MIMO, VoiceEngineMode.QWEN_FLASH, VoiceEngineMode.DOUBAO_TTS,
        VoiceEngineMode.DOUBAO_TTS_V3, VoiceEngineMode.DEEPSEEK -> true
        else -> false
    }

internal fun Request.Builder.pcmHeaders(config: OpenAiVoiceConfig, token: String) {
    val mode = config.ttsEngine
    if (mode == VoiceEngineMode.DOUBAO_TTS || mode == VoiceEngineMode.DOUBAO_TTS_V3) {
        if (token.isNotEmpty()) header("X-Api-Key", token)
        if (mode == VoiceEngineMode.DOUBAO_TTS_V3) {
            header("X-Request-Id", UUID.randomUUID().toString())
        } else {
            header("X-Api-Resource-Id", config.ttsModel)
            header("X-Api-Request-Id", UUID.randomUUID().toString())
            header("X-Api-Connect-Id", UUID.randomUUID().toString())
        }
    } else {
        if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        if (mode == VoiceEngineMode.QWEN_FLASH) header("X-DashScope-SSE", "enable")
        if (mode == VoiceEngineMode.MIMO) header("Accept", "text/event-stream")
    }
}

internal fun OpenAiVoiceConfig.pcmRequest(text: String): JSONObject {
    val input = JSONObject().put("text", text)
    val format = JSONObject().put("format", "pcm").put("sample_rate", 24000)
    return when (ttsEngine) {
        VoiceEngineMode.QWEN_FLASH -> JSONObject().put("model", ttsModel)
            .put("input", input.put("voice", ttsVoice).put("language_type", "Auto").apply {
                if (supportsStyle && style.isNotBlank()) put("instructions", style)
            })
        VoiceEngineMode.MIMO -> {
            val messages = JSONArray()
            if (style.isNotBlank()) messages.put(JSONObject().put("role", "user").put("content", style))
            messages.put(JSONObject().put("role", "assistant").put("content", text))
            JSONObject().put("model", ttsModel).put("messages", messages).put("stream", true)
                .put("audio", JSONObject().put("format", "pcm16").put("voice", ttsVoice))
        }
        VoiceEngineMode.DEEPSEEK -> input.put("voice_id", ttsVoice).put("format", "pcm").put("filter_markdown", true)
        VoiceEngineMode.DOUBAO_TTS -> JSONObject().put("req_params", input.put("speaker", ttsVoice).put("audio_params", format))
        VoiceEngineMode.DOUBAO_TTS_V3 -> input.put("model_id", ttsModel).put("output_format", format).put("enable_subtitle", false)
        else -> error("Unsupported reading protocol")
    }
}

private const val MAX_EVENT = 2 * 1024 * 1024

/** Parse directly from the response. Never follow a service-supplied audio URL. */
internal fun OpenAiVoiceConfig.readPcm(body: ResponseBody, limit: Int): ByteArray {
    val source = body.source()
    if (ttsEngine == VoiceEngineMode.DEEPSEEK) {
        val type = body.contentType()
        require(type?.type == "audio" || type?.subtype == "octet-stream")
        require(!source.request(MAX_TTS_AUDIO_BYTES.toLong() + 1))
        val bytes = source.readByteArray()
        require(bytes.isNotEmpty())
        return monoPcmWav(bytes, 24000)
    }
    val decoder = PcmEvents(ttsEngine)
    val sse = ttsEngine == VoiceEngineMode.MIMO || ttsEngine == VoiceEngineMode.QWEN_FLASH
    val data = StringBuilder()
    var remaining = limit
    while (!decoder.finished && !source.exhausted()) {
        val line = try {
            source.readUtf8LineStrict(MAX_EVENT.toLong())
        } catch (e: EOFException) {
            if (source.buffer.size > MAX_EVENT) throw e
            source.readUtf8()
        }
        remaining -= line.toByteArray().size + 1
        require(remaining >= 0)
        when {
            !sse -> if (line.isNotBlank()) decoder.accept(line)
            line.isEmpty() -> {
                if (data.isNotEmpty()) decoder.accept(data.toString())
                data.clear()
            }
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.substring(5).removePrefix(" "))
                require(data.length <= MAX_EVENT)
            }
        }
    }
    if (!decoder.finished && data.isNotEmpty()) decoder.accept(data.toString())
    return decoder.wav()
}

private class PcmEvents(private val mode: VoiceEngineMode) {
    val audio = ByteArrayOutputStream()
    var finished = false
        private set

    fun accept(payload: String) {
        val response = JSONObject(payload)
        require(response.isNull("error"))
        when (mode) {
            VoiceEngineMode.QWEN_FLASH -> {
                require(response.optString("code").isBlank() && response.optInt("status_code", 200) == 200)
                val output = response.getJSONObject("output")
                append(output.objectOrNull("audio"), "data")
                finished = output.optString("finish_reason") == "stop"
            }
            VoiceEngineMode.MIMO -> {
                val choices = response.getJSONArray("choices")
                if (choices.length() == 0) return
                val choice = choices.getJSONObject(0)
                append(choice.objectOrNull("delta")?.objectOrNull("audio"), "data")
                if (!choice.isNull("finish_reason")) {
                    require(choice.get("finish_reason") == "stop")
                    finished = true
                }
            }
            VoiceEngineMode.DOUBAO_TTS -> {
                val code = response.getInt("code")
                require(code == 0 || code == 20000000)
                append(response, "data")
                finished = code == 20000000
            }
            VoiceEngineMode.DOUBAO_TTS_V3 -> when (response.getString("event")) {
                "ready", "alignment" -> Unit
                "audio" -> append(response, "audio")
                "final" -> finished = response.optBoolean("is_final") &&
                    response.optString("reason") == "TTS_STREAM_FINAL_REASON_CLOSED"
                else -> throw IllegalArgumentException()
            }
            else -> throw IllegalArgumentException()
        }
    }

    private fun JSONObject.objectOrNull(name: String) = if (isNull(name)) null else getJSONObject(name)

    private fun append(value: JSONObject?, key: String) {
        if (value == null || value.isNull(key)) return
        val bytes = Base64.getDecoder().decode(value.get(key) as String)
        require(bytes.size <= MAX_TTS_AUDIO_BYTES - audio.size())
        audio.write(bytes)
    }

    fun wav(): ByteArray {
        require(finished && audio.size() > 0)
        return monoPcmWav(audio.toByteArray(), 24000)
    }
}
