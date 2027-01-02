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

internal const val MAX_READING_CATALOG_VOICES = 1000

internal data class GeminiCatalogPage(val voices: List<ReadingVoice>, val nextToken: String?)

internal fun decodeGeminiCatalogPage(bytes: ByteArray, prebuiltOnly: Boolean): GeminiCatalogPage {
    val response = JSONObject(bytes.toString(Charsets.UTF_8))
    require(response.isNull("error"))
    val nextToken = listOf("next_page_token", "nextPageToken").firstNotNullOfOrNull { key ->
        if (response.isNull(key)) null else {
            val token = response.get(key) as String
            require(token.length <= 2048 && token.none(Char::isISOControl))
            token.takeUnless(String::isBlank)
        }
    }
    val rows = if (response.isNull("voices")) null else response.getJSONArray("voices")
    val voices = rows?.objects().orEmpty().mapNotNull { item ->
        val id = item.catalogField("voice_id", "voiceId", "id")
            ?: item.catalogField("name")?.substringAfterLast('/') ?: return@mapNotNull null
        val type = item.catalogField("type", "voice_type", "voiceType").orEmpty().uppercase()
        val group = when {
            "REPLICAT" in type || "CLON" in type -> ReadingVoiceGroup.REPLICATED
            "PROMPT" in type || "DESIGN" in type -> ReadingVoiceGroup.DESIGNED
            "PREBUILT" in type || "SYSTEM" in type -> ReadingVoiceGroup.SERVICE_PRESET
            id.startsWith("voice_") -> ReadingVoiceGroup.DESIGNED
            type.isEmpty() && prebuiltOnly -> ReadingVoiceGroup.SERVICE_PRESET
            else -> ReadingVoiceGroup.SERVICE
        }
        if (prebuiltOnly && group != ReadingVoiceGroup.SERVICE_PRESET) return@mapNotNull null
        item.catalogVoice(id, item.catalogField("display_name", "displayName"), group)
    }.distinctBy { it.id }.take(MAX_READING_CATALOG_VOICES + 1).toList()
    return GeminiCatalogPage(voices, nextToken)
}

internal fun decodeMiniMaxCatalog(bytes: ByteArray): ReadingVoiceCatalog {
    val response = JSONObject(bytes.toString(Charsets.UTF_8))
    response.checkMiniMax()
    val voices = sequenceOf(
        "voice_cloning" to ReadingVoiceGroup.REPLICATED,
        "voice_generation" to ReadingVoiceGroup.DESIGNED,
        "system_voice" to ReadingVoiceGroup.SERVICE_PRESET,
    ).flatMap { (field, group) ->
        val rows = if (response.isNull(field)) null else response.getJSONArray(field)
        rows?.objects().orEmpty().mapNotNull { it.catalogVoice(it.catalogField("voice_id"), it.catalogField("voice_name"), group) }
    }.distinctBy { it.id }.take(MAX_READING_CATALOG_VOICES + 1).toList()
    return ReadingVoiceCatalog(voices.take(MAX_READING_CATALOG_VOICES), voices.size > MAX_READING_CATALOG_VOICES)
}

private fun JSONObject.catalogField(vararg keys: String): String? = keys.firstNotNullOfOrNull {
    (opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty)
}

private fun JSONObject.catalogVoice(id: String?, label: String?, group: ReadingVoiceGroup): ReadingVoice? {
    if (id.isNullOrBlank() || id.length > 256 || id.any { it.isISOControl() || it.category == CharCategory.FORMAT }) return null
    val name = label.orEmpty().cleanLabel()
    val raw = opt("description")
    val description = if (raw is JSONArray) (0 until minOf(5, raw.length()))
        .mapNotNull { (raw.opt(it) as? String)?.cleanLabel() }.joinToString(" ") else (raw as? String).orEmpty()
    val tags = listOf("language_code", "languageCode", "gender", "pitch", "accent").mapNotNull { (opt(it) as? String)?.cleanLabel() }
    return ReadingVoice(id, name.ifBlank { id }, (tags.distinct() + description).joinToString(" ").cleanLabel(), group)
}

private fun String.cleanLabel(): String = take(256).let { clipped ->
    if (clipped.lastOrNull()?.isHighSurrogate() == true) clipped.dropLast(1) else clipped
}.map { if (it.isISOControl() || it.category == CharCategory.FORMAT) ' ' else it }.joinToString("").trim()
