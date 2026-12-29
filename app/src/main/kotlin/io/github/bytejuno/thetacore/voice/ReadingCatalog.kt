package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings

internal data class ReadingVoice(val id: String, val name: String = id, val description: String = "")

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
    else -> OpenAiVoiceConfig(ttsEngine = engine)
}

internal fun readingModels(engine: VoiceEngineMode): List<String> = when (engine) {
    VoiceEngineMode.SYSTEM, VoiceEngineMode.QWEN_FLASH, VoiceEngineMode.MIMO,
    VoiceEngineMode.DEEPSEEK, VoiceEngineMode.DOUBAO_REALTIME, VoiceEngineMode.QWEN_REALTIME -> emptyList()
    VoiceEngineMode.OPENAI_COMPATIBLE -> listOf("tts-1", "tts-1-hd", "gpt-4o-mini-tts")
    VoiceEngineMode.MINIMAX -> listOf("speech-2.8-hd", "speech-2.8-turbo")
    VoiceEngineMode.GEMINI -> listOf("gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts", "gemini-2.5-flash-preview-tts")
}

internal val OpenAiVoiceConfig.legacyGemini: Boolean
    get() = ttsEngine == VoiceEngineMode.GEMINI && ttsModel.trim().startsWith("gemini-2.")

internal val OpenAiVoiceConfig.supportsStyle: Boolean
    get() = when (ttsEngine) {
        VoiceEngineMode.OPENAI_COMPATIBLE -> !ttsModel.trim().startsWith("tts-1")
        VoiceEngineMode.GEMINI -> !legacyGemini
        else -> false
    }

internal fun builtInVoices(config: OpenAiVoiceConfig): List<ReadingVoice> = when (config.ttsEngine) {
    VoiceEngineMode.SYSTEM, VoiceEngineMode.QWEN_FLASH, VoiceEngineMode.MIMO,
    VoiceEngineMode.DEEPSEEK, VoiceEngineMode.DOUBAO_REALTIME, VoiceEngineMode.QWEN_REALTIME -> emptyList()
    VoiceEngineMode.GEMINI -> ("Zephyr Puck Charon Kore Fenrir Leda Orus Aoede Callirrhoe Autonoe Enceladus " +
        "Iapetus Umbriel Algieba Despina Erinome Algenib Rasalgethi Laomedeia Achernar Alnilam Schedar " +
        "Gacrux Pulcherrima Achird Zubenelgenubi Vindemiatrix Sadachbia Sadaltager Sulafat").split(' ')
    VoiceEngineMode.MINIMAX -> listOf("Chinese (Mandarin)_Lyrical_Voice", "Chinese (Mandarin)_Reliable_Executive",
        "Chinese (Mandarin)_News_Anchor", "Chinese (Mandarin)_HK_Flight_Attendant", "English_expressive_narrator",
        "English_Graceful_Lady", "English_Insightful_Speaker", "Japanese_Whisper_Belle")
    VoiceEngineMode.OPENAI_COMPATIBLE -> listOf("alloy", "echo", "fable", "onyx", "nova", "shimmer") +
        if (config.supportsStyle) listOf("ash", "ballad", "coral", "sage", "verse", "marin", "cedar") else emptyList()
}.map { ReadingVoice(it, it.replace('_', ' ')) }

internal fun filterVoices(voices: List<ReadingVoice>, query: String): List<ReadingVoice> {
    val words = query.trim().split(Regex("\\s+"))
    return voices.distinctBy { it.id }.filter { voice ->
        words.all { part -> voice.name.contains(part, ignoreCase = true) ||
            voice.id.contains(part, ignoreCase = true) || voice.description.contains(part, ignoreCase = true) }
    }
}
