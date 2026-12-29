package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal val recognitionLanguages = listOf("" to R.string.dictation_auto, "zh" to R.string.dictation_zh, "en" to R.string.dictation_en)

internal fun defaultInputConfig(engine: VoiceEngineMode) = when (engine) {
    VoiceEngineMode.DEEPSEEK -> OpenAiVoiceConfig(asrEngine = engine,
        baseUrl = "https://api.deepseek.com/v1", asrModel = "DeepSeek ASR")
    VoiceEngineMode.QWEN_REALTIME -> OpenAiVoiceConfig(asrEngine = engine,
        baseUrl = "https://dashscope.aliyuncs.com", asrModel = "qwen3-asr-flash-realtime")
    VoiceEngineMode.DOUBAO_REALTIME -> OpenAiVoiceConfig(asrEngine = engine,
        baseUrl = "https://openspeech.bytedance.com", asrModel = "volc.seedasr.sauc.duration")
    VoiceEngineMode.QWEN_FLASH -> OpenAiVoiceConfig(asrEngine = engine,
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1", asrModel = "qwen3-asr-flash")
    VoiceEngineMode.MIMO -> OpenAiVoiceConfig(asrEngine = engine,
        baseUrl = "https://api.xiaomimimo.com/v1", asrModel = "mimo-v2.5-asr")
    else -> OpenAiVoiceConfig(asrEngine = engine)
}

internal val OpenAiVoiceConfig.inputChatProtocol: Boolean
    get() = asrEngine == VoiceEngineMode.QWEN_FLASH || asrEngine == VoiceEngineMode.MIMO

internal fun OpenAiVoiceConfig.recognitionBody(wav: ByteArray): JSONObject {
    require(inputChatProtocol && wav.size in 46..MAX_VOICE_PCM_BYTES + 44)
    val qwen = asrEngine == VoiceEngineMode.QWEN_FLASH
    val messages = JSONArray()
    if (qwen && recognitionContext.isNotEmpty()) {
        messages.put(JSONObject().put("role", "system").put("content", recognitionContext))
    }
    val data = "data:audio/wav;base64," + Base64.getEncoder().encodeToString(wav)
    val part = JSONObject().put("type", "input_audio").put("input_audio", JSONObject().put("data", data))
    messages.put(JSONObject().put("role", "user").put("content", JSONArray().put(part)))
    val options = JSONObject()
    if (qwen) options.put("enable_itn", normalizeNumbers)
    if (asrLanguage.isNotEmpty() || !qwen) options.put("language", asrLanguage.ifEmpty { "auto" })
    return JSONObject().put("model", asrModel).put("stream", false).put("messages", messages).put("asr_options", options)
}

internal fun recognitionText(response: JSONObject): String {
    require(response.isNull("error"))
    val choice = response.getJSONArray("choices").getJSONObject(0)
    if (choice.optString("finish_reason") == "length") throw VoiceFailure(R.string.dictation_incomplete)
    require(choice.optString("finish_reason") == "stop")
    val transcript = choice.getJSONObject("message").get("content") as String
    return transcript.trim()
}
