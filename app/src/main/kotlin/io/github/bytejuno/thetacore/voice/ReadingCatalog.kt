package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings

internal enum class ReadingVoiceGroup(val title: Int, val filter: Int) {
    REPLICATED(R.string.speech_voices_replicated, R.string.speech_filter_replicated),
    DESIGNED(R.string.speech_voices_designed, R.string.speech_filter_designed),
    SERVICE_PRESET(R.string.speech_voices_service_preset, R.string.speech_filter_preset),
    SERVICE(R.string.speech_source, R.string.speech_filter_service),
    BUILT_IN(R.string.speech_offline, R.string.speech_filter_builtin),
}

internal data class ReadingVoice(
    val id: String,
    val name: String = id,
    val description: String = "",
    val group: ReadingVoiceGroup = ReadingVoiceGroup.BUILT_IN,
)

internal data class ReadingVoiceCatalog(val voices: List<ReadingVoice>, val partial: Boolean = false)

internal val VoiceEngineMode.hasReadingCatalog: Boolean
    get() = this == VoiceEngineMode.MINIMAX || this == VoiceEngineMode.GEMINI

internal fun ReadingVoice.localized(strings: UiStrings): ReadingVoice {
    val tag = when (id.substringAfter("Chinese (Mandarin)_").removePrefix("English_").removePrefix("Japanese_")) {
        "Zephyr", "Autonoe" -> R.string.speech_tone_bright
        "Puck", "Laomedeia" -> R.string.speech_tone_upbeat
        "Charon", "Rasalgethi" -> R.string.speech_tone_explainer
        "Kore", "Orus", "Alnilam" -> R.string.speech_tone_firm
        "Fenrir" -> R.string.speech_tone_excited
        "Leda" -> R.string.speech_tone_young
        "Aoede" -> R.string.speech_tone_breezy
        "Callirrhoe", "Umbriel" -> R.string.speech_tone_relaxed
        "Enceladus" -> R.string.speech_tone_breathy
        "Iapetus", "Erinome" -> R.string.speech_tone_clear
        "Algieba", "Despina" -> R.string.speech_tone_smooth
        "Algenib" -> R.string.speech_tone_gravel
        "Achernar" -> R.string.speech_tone_soft
        "Schedar" -> R.string.speech_tone_steady
        "Gacrux" -> R.string.speech_tone_mature
        "Pulcherrima" -> R.string.speech_tone_direct
        "Achird" -> R.string.speech_tone_friendly
        "Zubenelgenubi" -> R.string.speech_tone_casual
        "Vindemiatrix" -> R.string.speech_tone_gentle
        "Sadachbia" -> R.string.speech_tone_lively
        "Sadaltager" -> R.string.speech_tone_expert
        "Sulafat" -> R.string.speech_tone_warm
        "Lyrical_Voice" -> R.string.speech_tone_lyrical
        "Reliable_Executive" -> R.string.speech_tone_executive
        "News_Anchor" -> R.string.speech_tone_news
        "HK_Flight_Attendant" -> R.string.speech_tone_flight
        "expressive_narrator" -> R.string.speech_tone_narrator
        "Graceful_Lady" -> R.string.speech_tone_graceful
        "Insightful_Speaker" -> R.string.speech_tone_insight
        "Whisper_Belle" -> R.string.speech_tone_whisper
        else -> return this
    }
    return copy(description = strings.get(tag))
}

internal fun defaultReadingConfig(engine: VoiceEngineMode): OpenAiVoiceConfig = when (engine) {
    VoiceEngineMode.MINIMAX -> OpenAiVoiceConfig(ttsEngine = engine, baseUrl = "https://api.minimax.io/v1",
        ttsModel = "speech-2.8-hd", ttsVoice = "Chinese (Mandarin)_Lyrical_Voice")
    VoiceEngineMode.GEMINI -> OpenAiVoiceConfig(ttsEngine = engine,
        baseUrl = "https://generativelanguage.googleapis.com/v1beta", ttsModel = "gemini-3.8-flash-tts", ttsVoice = "Kore")
    VoiceEngineMode.QWEN_FLASH -> OpenAiVoiceConfig(ttsEngine = engine,
        baseUrl = "https://dashscope.aliyuncs.com/api/v1", ttsModel = "qwen3-tts-flash", ttsVoice = "Cherry")
    VoiceEngineMode.MIMO -> OpenAiVoiceConfig(ttsEngine = engine,
        baseUrl = "https://api.xiaomimimo.com/v1", ttsModel = "mimo-v2.5-tts", ttsVoice = "mimo_default")
    VoiceEngineMode.DOUBAO_TTS -> OpenAiVoiceConfig(ttsEngine = engine,
        baseUrl = "https://openspeech.bytedance.com/api/v3", ttsModel = "seed-tts-2.0", ttsVoice = "zh_female_vv_uranus_bigtts")
    VoiceEngineMode.DOUBAO_TTS_V3 -> OpenAiVoiceConfig(ttsEngine = engine,
        baseUrl = "https://voice.cn-beijing.volces.com/api/v3", ttsModel = "doubao-seed-tts-3.0",
        ttsVoice = "multi_female_tuanzi_v3_uranus_bigtts")
    VoiceEngineMode.DEEPSEEK -> OpenAiVoiceConfig(ttsEngine = engine,
        baseUrl = "https://api.deepseek.com/v1", ttsModel = "DeepSeek", ttsVoice = "stella")
    else -> OpenAiVoiceConfig(ttsEngine = engine)
}

internal fun readingModels(engine: VoiceEngineMode): List<String> = when (engine) {
    VoiceEngineMode.SYSTEM, VoiceEngineMode.DEEPSEEK, VoiceEngineMode.DOUBAO_REALTIME, VoiceEngineMode.QWEN_REALTIME -> emptyList()
    VoiceEngineMode.QWEN_FLASH -> listOf("qwen3-tts-flash", "qwen3-tts-instruct-flash")
    VoiceEngineMode.MIMO, VoiceEngineMode.DOUBAO_TTS, VoiceEngineMode.DOUBAO_TTS_V3 -> listOf(defaultReadingConfig(engine).ttsModel)
    VoiceEngineMode.OPENAI_COMPATIBLE -> listOf("tts-1", "tts-1-hd", "gpt-4o-mini-tts")
    VoiceEngineMode.MINIMAX -> listOf("speech-2.8-hd", "speech-2.8-turbo")
    VoiceEngineMode.GEMINI -> listOf("gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts", "gemini-2.5-flash-preview-tts")
}

internal val OpenAiVoiceConfig.legacyGemini: Boolean
    get() = ttsEngine == VoiceEngineMode.GEMINI && ttsModel.trim().startsWith("gemini-2.")

internal val OpenAiVoiceConfig.supportsStyle: Boolean
    get() = when (ttsEngine) {
        VoiceEngineMode.OPENAI_COMPATIBLE -> !ttsModel.trim().startsWith("tts-1")
        VoiceEngineMode.MIMO -> true
        VoiceEngineMode.QWEN_FLASH -> ttsModel.trim().startsWith("qwen3-tts-instruct-")
        VoiceEngineMode.GEMINI -> !legacyGemini
        else -> false
    }

internal fun builtInVoices(config: OpenAiVoiceConfig): List<ReadingVoice> = when (config.ttsEngine) {
    VoiceEngineMode.SYSTEM, VoiceEngineMode.DOUBAO_REALTIME, VoiceEngineMode.QWEN_REALTIME -> emptyList()
    VoiceEngineMode.QWEN_FLASH -> listOf("Cherry", "Serena", "Ethan", "Chelsie", "Momo", "Vivian", "Moon", "Maia")
    VoiceEngineMode.MIMO -> listOf("mimo_default", "冰糖", "茉莉", "苏打", "白桦", "Mia", "Chloe", "Milo", "Dean")
    VoiceEngineMode.DEEPSEEK -> listOf("stella", "tide")
    VoiceEngineMode.DOUBAO_TTS -> listOf("zh_female_vv", "zh_female_xiaohe", "zh_male_m191", "zh_male_taocheng",
        "zh_male_liufei", "zh_female_cancan").map { it + "_uranus_bigtts" }
    VoiceEngineMode.DOUBAO_TTS_V3 -> listOf("multi_female_tuanzi", "multi_female_xiaohe_taiwan", "multi_male_m191",
        "multi_male_taocheng", "multi_female_wenroushunv").map { it + "_v3_uranus_bigtts" }
    VoiceEngineMode.GEMINI -> ("Zephyr Puck Charon Kore Fenrir Leda Orus Aoede Callirrhoe Autonoe Enceladus " +
        "Iapetus Umbriel Algieba Despina Erinome Algenib Rasalgethi Laomedeia Achernar Alnilam Schedar " +
        "Gacrux Pulcherrima Achird Zubenelgenubi Vindemiatrix Sadachbia Sadaltager Sulafat").split(' ')
    VoiceEngineMode.MINIMAX -> listOf("Chinese (Mandarin)_Lyrical_Voice", "Chinese (Mandarin)_Reliable_Executive",
        "Chinese (Mandarin)_News_Anchor", "Chinese (Mandarin)_HK_Flight_Attendant", "English_expressive_narrator",
        "English_Graceful_Lady", "English_Insightful_Speaker", "Japanese_Whisper_Belle")
    VoiceEngineMode.OPENAI_COMPATIBLE -> listOf("alloy", "echo", "fable", "onyx", "nova", "shimmer") +
        if (config.supportsStyle) listOf("ash", "ballad", "coral", "sage", "verse", "marin", "cedar") else emptyList()
}.map { ReadingVoice(it, it.replace('_', ' ')) }

internal fun voiceGroups(remote: List<ReadingVoice>, builtIn: List<ReadingVoice>) =
    (remote + builtIn).distinctBy { it.id }.groupBy { it.group }

internal fun filterVoices(voices: List<ReadingVoice>, query: String): List<ReadingVoice> {
    val words = query.trim().split(Regex("\\s+"))
    return voices.distinctBy { it.id }.filter { voice ->
        words.all { part -> voice.name.contains(part, ignoreCase = true) ||
            voice.id.contains(part, ignoreCase = true) || voice.description.contains(part, ignoreCase = true) }
    }
}
