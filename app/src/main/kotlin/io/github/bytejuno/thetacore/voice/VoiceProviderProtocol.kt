package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

private fun one(item: JSONObject) = JSONArray().put(item)

internal val OpenAiVoiceConfig.speechPath: String
    get() = when (ttsEngine) {
        VoiceEngineMode.QWEN_FLASH -> "/services/aigc/multimodal-generation/generation"
        VoiceEngineMode.MIMO -> "/chat/completions"
        VoiceEngineMode.DEEPSEEK -> "/tools/tts"
        VoiceEngineMode.DOUBAO_TTS -> "/tts/unidirectional"
        VoiceEngineMode.DOUBAO_TTS_V3 -> "/text-to-speech/$ttsVoice/streaming"
        VoiceEngineMode.MINIMAX -> "/t2a_v2"
        VoiceEngineMode.GEMINI -> if (legacyGemini) "/models/$ttsModel:generateContent" else "/interactions"
        else -> "/audio/speech"
    }

internal fun OpenAiVoiceConfig.speechBody(text: String, rate: Float): JSONObject {
    val prompt = JSONObject().put("text", text)
    return when {
        ttsEngine.pcmReading -> pcmRequest(text)
        ttsEngine == VoiceEngineMode.MINIMAX -> JSONObject().put("model", ttsModel).put("text", text)
            .put("stream", false).put("language_boost", "auto").put("output_format", "hex")
            .put("voice_setting", JSONObject().put("voice_id", ttsVoice).put("speed", rate.coerceIn(.5f, 2f).toDouble()))
            .put("audio_setting", JSONObject().put("format", "mp3").put("sample_rate", 32000)
                .put("bitrate", 128000).put("channel", 1))
        legacyGemini -> {
            val voice = JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", ttsVoice))
            JSONObject().put("contents", one(JSONObject().put("parts", one(prompt))))
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                    .put("speechConfig", JSONObject().put("voiceConfig", voice)))
        }
        ttsEngine == VoiceEngineMode.GEMINI -> {
            prompt.put("type", "text")
            if (style.isNotEmpty()) prompt.put("annotations", one(JSONObject().put("type", "speech_metadata").put("style", style)))
            JSONObject().put("model", ttsModel).put("store", false)
                .put("input", one(JSONObject().put("type", "user_input").put("content", one(prompt))))
                .put("response_format", JSONObject().put("type", "audio"))
                .put("generation_config", JSONObject().put("speech_config", one(JSONObject().put("voice", ttsVoice))))
        }
        else -> JSONObject().put("model", ttsModel).put("input", text).put("voice", ttsVoice)
            .put("response_format", "mp3").put("speed", rate.coerceIn(.25f, 4f).toDouble()).apply {
                if (supportsStyle && style.isNotEmpty()) put("instructions", style)
            }
    }
}

private fun JSONObject.checkMiniMax() {
    val status = getJSONObject("base_resp").get("status_code")
    if (status == 1004) throw VoiceFailure(R.string.voice_auth_failed)
    require(status == 0)
}

private fun JSONArray.objects(): Sequence<JSONObject> = (0 until length()).asSequence().mapNotNull { optJSONObject(it) }

private fun JSONObject.audio(): ByteArray {
    val encoded = get("data") as String
    require(encoded.isNotEmpty() && encoded.length <= ((MAX_TTS_AUDIO_BYTES + 2) / 3) * 4)
    return Base64.getDecoder().decode(encoded).also { require(it.size in 1..MAX_TTS_AUDIO_BYTES) }
}

internal fun OpenAiVoiceConfig.decodeSpeech(bytes: ByteArray): ByteArray {
    require(bytes.isNotEmpty())
    if (ttsEngine != VoiceEngineMode.GEMINI && ttsEngine != VoiceEngineMode.MINIMAX) return bytes
    val response = JSONObject(bytes.toString(Charsets.UTF_8))
    if (ttsEngine == VoiceEngineMode.MINIMAX) {
        response.checkMiniMax()
        val hex = response.getJSONObject("data").get("audio") as String
        require(hex.length in 2..2 * MAX_TTS_AUDIO_BYTES && hex.length % 2 == 0)
        return ByteArray(hex.length / 2) { i ->
            (hex[2 * i].digitToInt(16) * 16 + hex[2 * i + 1].digitToInt(16)).toByte()
        }
    }
    if (legacyGemini) {
        val part = response.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            .objects().mapNotNull { it.optJSONObject("inlineData") }.first { it.optString("mimeType").startsWith("audio/", true) }
        val mime = part.getString("mimeType").lowercase().split(';').map { it.trim() }
        require(mime.first() == "audio/l16" || mime.first() == "audio/pcm")
        val rate = mime.firstOrNull { it.startsWith("rate=") }?.substringAfter('=')?.toInt() ?: 24000
        return monoPcmWav(part.audio(), rate)
    }
    val wav = response.getJSONArray("steps").objects().filter { it.optString("type") == "model_output" }
        .flatMap { it.getJSONArray("content").objects() }.last { it.optString("type") == "audio" }.audio()
    require(wav.size > 44 && wav.decodeToString(0, 4) == "RIFF" && wav.decodeToString(8, 12) == "WAVE")
    return wav
}

private fun String.cleanLabel() = take(256).map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()

internal fun decodeCatalog(bytes: ByteArray, gemini: Boolean): List<ReadingVoice> {
    val response = JSONObject(bytes.toString(Charsets.UTF_8))
    if (!gemini) response.checkMiniMax()
    val arrays = if (gemini) listOf(response.getJSONArray("voices")) else
        listOf("voice_cloning", "voice_generation", "system_voice").mapNotNull { response.optJSONArray(it) }
    require(arrays.isNotEmpty())
    return arrays.asSequence().flatMap { it.objects() }.mapNotNull { item ->
        val id = (item.opt(if (gemini) "id" else "voice_id") as? String)?.trim() ?: return@mapNotNull null
        if (id.isEmpty() || id.length > 256 || id.any(Char::isISOControl)) return@mapNotNull null
        val name = (item.opt(if (gemini) "display_name" else "voice_name") as? String).orEmpty().cleanLabel()
        val raw = item.opt("description")
        val description = if (raw is JSONArray) (0 until minOf(5, raw.length()))
            .mapNotNull { raw.opt(it) as? String }.joinToString(" ") else (raw as? String).orEmpty()
        val tags = listOf("language_code", "gender", "pitch").mapNotNull { item.opt(it) as? String }
        ReadingVoice(id, name.ifBlank { id }, (tags + description).joinToString(" ").cleanLabel())
    }.distinctBy { it.id }.take(1000).toList()
}
