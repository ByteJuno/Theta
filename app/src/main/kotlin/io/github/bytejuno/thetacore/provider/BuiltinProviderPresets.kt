package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiChatConfig

enum class BuiltinProviderCategory { GLOBAL, CHINA, LOCAL }

data class BuiltinStarterModel(
    val modelId: String,
    val alias: String? = null,
    val contextWindow: Int? = null,
    val maxOutputTokens: Int? = null,
    val reasoningLevels: List<String>? = null,
    val supportsImageInput: Boolean = true,
    val chat: Boolean = true,
    val image: Boolean = false,
)

internal data class BuiltinProviderPreset(
    val id: String,
    val displayNameRes: Int,
    val defaultName: String,
    val category: BuiltinProviderCategory,
    val protocol: String,
    val baseUrl: String,
    val noAuth: Boolean = false,
    val compat: OpenAiChatConfig.Compat = OpenAiChatConfig.Compat(),
    val starterModels: List<BuiltinStarterModel>,
    val brand: LlmBrand,
)

/** Suggestions only. Discovery and capability probes are always explicit user actions. */
internal object BuiltinProviderPresets {
    private fun model(id: String, context: Int, vision: Boolean = true) =
        BuiltinStarterModel(id, contextWindow = context, supportsImageInput = vision)
    private fun imageModel(id: String) =
        BuiltinStarterModel(id, supportsImageInput = false, chat = false, image = true)
    private fun reasoning(replay: Boolean = false, vision: Boolean = true) =
        OpenAiChatConfig.Compat(reasoningField = "reasoning_content", replayReasoning = replay, supportsImageInput = vision)

    val all: List<BuiltinProviderPreset> = listOf(
        BuiltinProviderPreset("openai", R.string.preset_openai, "OpenAI", BuiltinProviderCategory.GLOBAL,
            "openai-responses", "https://api.openai.com/v1", brand = LlmBrand.OPENAI,
            starterModels = listOf(model("gpt-5.4", 400_000), model("gpt-5.4-mini", 400_000), model("o4-mini", 200_000), imageModel("gpt-image-1"))),
        BuiltinProviderPreset("anthropic", R.string.preset_anthropic, "Anthropic", BuiltinProviderCategory.GLOBAL,
            "anthropic", "https://api.anthropic.com/v1", brand = LlmBrand.ANTHROPIC,
            starterModels = listOf(model("claude-sonnet-4-6", 200_000), model("claude-opus-4-6", 200_000), model("claude-haiku-4-5", 200_000))),
        BuiltinProviderPreset("gemini", R.string.preset_gemini, "Google Gemini", BuiltinProviderCategory.GLOBAL,
            "gemini", "https://generativelanguage.googleapis.com/v1beta", brand = LlmBrand.GEMINI,
            starterModels = listOf(model("gemini-2.5-pro", 1_000_000), model("gemini-2.5-flash", 1_000_000), model("gemini-2.5-flash-lite", 1_000_000), imageModel("gemini-2.5-flash-image"))),
        BuiltinProviderPreset("vertex-ai", R.string.vertex_preset, "Google Vertex AI", BuiltinProviderCategory.GLOBAL,
            "gemini", io.github.bytejuno.thetacore.agent.provider.gemini.VertexEndpoint().baseUrl, brand = LlmBrand.GEMINI,
            starterModels = listOf(model("gemini-3.8-flash", 1_000_000), model("gemini-3.5-flash", 1_000_000), imageModel("gemini-3-pro-image"))),
        BuiltinProviderPreset("openrouter", R.string.preset_openrouter, "OpenRouter", BuiltinProviderCategory.GLOBAL,
            "openai-chat", "https://openrouter.ai/api/v1", brand = LlmBrand.OPENROUTER,
            starterModels = listOf(model("anthropic/claude-sonnet-4.6", 200_000), model("openai/gpt-5.4", 400_000), model("google/gemini-2.5-pro", 1_000_000))),
        BuiltinProviderPreset("xai", R.string.preset_xai, "xAI", BuiltinProviderCategory.GLOBAL,
            "openai-chat", "https://api.x.ai/v1", brand = LlmBrand.XAI,
            starterModels = listOf(model("grok-4", 256_000), model("grok-3-mini", 131_072), imageModel("grok-imagine-image-2.0"), imageModel("grok-2-image"))),
        BuiltinProviderPreset("deepseek", R.string.preset_deepseek, "DeepSeek", BuiltinProviderCategory.CHINA,
            "openai-chat", "https://api.deepseek.com/v1", brand = LlmBrand.DEEPSEEK, compat = reasoning(replay = true, vision = false),
            starterModels = listOf(model("deepseek-chat", 128_000, false), model("deepseek-reasoner", 128_000, false))),
        BuiltinProviderPreset("bailian", R.string.preset_bailian, "Alibaba Bailian / DashScope", BuiltinProviderCategory.CHINA,
            "openai-chat", "https://dashscope.aliyuncs.com/compatible-mode/v1", brand = LlmBrand.BAILIAN, compat = reasoning(),
            starterModels = listOf(model("qwen-plus", 1_000_000), model("qwen-max", 128_000), model("qwq-plus", 128_000), imageModel("qwen-image-2.0"), imageModel("qwen-image-2.0-pro"), imageModel("wanx-v1"))),
        BuiltinProviderPreset("moonshot", R.string.preset_moonshot, "Kimi / Moonshot", BuiltinProviderCategory.CHINA,
            "openai-chat", "https://api.moonshot.cn/v1", brand = LlmBrand.MOONSHOT, compat = reasoning(replay = true),
            starterModels = listOf(model("kimi-k2-0905-preview", 256_000), model("kimi-k2-thinking", 256_000))),
        BuiltinProviderPreset("siliconflow", R.string.preset_siliconflow, "SiliconFlow", BuiltinProviderCategory.CHINA,
            "openai-chat", "https://api.siliconflow.cn/v1", brand = LlmBrand.SILICONFLOW, compat = reasoning(),
            starterModels = listOf(model("deepseek-ai/DeepSeek-V3", 128_000), model("deepseek-ai/DeepSeek-R1", 128_000), model("Qwen/Qwen3-235B-A22B", 128_000), imageModel("Kwai-Kolors/Kolors"), imageModel("Qwen/Qwen-Image-Edit"))),
        BuiltinProviderPreset("zai", R.string.preset_zai, "Z.AI / Zhipu", BuiltinProviderCategory.CHINA,
            "openai-chat", "https://open.bigmodel.cn/api/paas/v4", brand = LlmBrand.ZAI, compat = reasoning(),
            starterModels = listOf(model("glm-4.5", 128_000), model("glm-4.5-air", 128_000))),
        BuiltinProviderPreset("doubao", R.string.preset_doubao, "Doubao / Volcengine", BuiltinProviderCategory.CHINA,
            "openai-chat", "https://ark.cn-beijing.volces.com/api/v3", brand = LlmBrand.DOUBAO, compat = reasoning(),
            starterModels = listOf(model("doubao-seed-1-6-250615", 256_000), imageModel("doubao-seedream-4-5-251128"), imageModel("doubao-seedream-3-0-t2i"))),
        BuiltinProviderPreset("minimax", R.string.preset_minimax, "MiniMax", BuiltinProviderCategory.CHINA,
            "openai-chat", "https://api.minimaxi.com/v1", brand = LlmBrand.MINIMAX, compat = reasoning(),
            starterModels = listOf(model("MiniMax-M1", 1_000_000))),
        BuiltinProviderPreset("stepfun", R.string.preset_stepfun, "StepFun", BuiltinProviderCategory.CHINA,
            "openai-chat", "https://api.stepfun.com/v1", brand = LlmBrand.STEPFUN,
            starterModels = listOf(model("step-2-16k", 16_000), model("step-1o-turbo-vision", 32_000))),
        BuiltinProviderPreset("mimo", R.string.preset_mimo, "Xiaomi MiMo", BuiltinProviderCategory.CHINA,
            "openai-chat", "https://api.xiaomimimo.com/v1", brand = LlmBrand.MIMO, compat = reasoning(),
            starterModels = listOf(model("mimo-v2-flash", 256_000))),
        BuiltinProviderPreset("ollama", R.string.preset_ollama, "Ollama", BuiltinProviderCategory.LOCAL,
            "openai-chat", "http://localhost:11434/v1", noAuth = true, brand = LlmBrand.OLLAMA,
            starterModels = listOf(model("qwen3:8b", 32_768), model("llama3.2", 128_000))),
        BuiltinProviderPreset("lmstudio", R.string.preset_lmstudio, "LM Studio", BuiltinProviderCategory.LOCAL,
            "openai-chat", "http://localhost:1234/v1", noAuth = true, brand = LlmBrand.OLLAMA,
            starterModels = listOf(model("local-model", 32_768))),
    )
}

private val nonChatModelMarkers = listOf(
    "embedding", "embed", "whisper", "tts", "rerank", "moderation", "dall-e", "imagen", "flux",
    "sdxl", "stable-diffusion", "realtime", "transcribe", "speech", "audio-preview",
    "babbage", "davinci", "text-similarity", "omni-moderation",
)

fun isLikelyNonChatModelId(modelId: String): Boolean =
    nonChatModelMarkers.any { modelId.contains(it, ignoreCase = true) }

/** Decimal K/M, truncated to whole thousands; exact MiB-sized windows remain easy to scan. */
fun formatContextWindowShort(tokens: Int): String = when {
    tokens >= 1_000_000 -> java.math.BigDecimal.valueOf(tokens.toLong())
        .divide(java.math.BigDecimal(1_000_000), 1, java.math.RoundingMode.DOWN).stripTrailingZeros().toPlainString() + "M"
    tokens >= 1_000 -> "${tokens / 1_000}K"
    else -> tokens.toString()
}
