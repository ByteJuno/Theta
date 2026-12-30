package io.github.bytejuno.thetacore.provider

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import io.github.bytejuno.thetacore.R
import java.net.URI
import java.util.Locale

/** Official full-color marks, with legible monochrome accents for local and unknown backends. */
internal enum class LlmBrand(
    @DrawableRes val iconRes: Int,
    val lightAccent: Color,
    val darkAccent: Color,
    val fullColor: Boolean = true,
) {
    OPENAI(R.drawable.provider_logo_openai, Color(0xFF006B53), Color(0xFF75DCC0)),
    CLAUDE(R.drawable.model_logo_claude, Color(0xFF934427), Color(0xFFFFB494)),
    ANTHROPIC(R.drawable.provider_logo_anthropic, Color(0xFF934427), Color(0xFFFFB494)),
    GEMINI(R.drawable.model_logo_gemini, Color(0xFF3056A6), Color(0xFFADC6FF)),
    GEMMA(R.drawable.model_logo_gemma, Color(0xFF3056A6), Color(0xFFADC6FF)),
    DEEPSEEK(R.drawable.provider_logo_deepseek, Color(0xFF3548B0), Color(0xFFB8BEFF)),
    QWEN(R.drawable.model_logo_qwen, Color(0xFF6741A5), Color(0xFFD1B7FF)),
    BAILIAN(R.drawable.provider_logo_bailian, Color(0xFF6741A5), Color(0xFFD1B7FF)),
    ZAI(R.drawable.model_logo_zai, Color(0xFF185D91), Color(0xFF94D2FF)),
    CHATGLM(R.drawable.model_logo_chatglm, Color(0xFF185D91), Color(0xFF94D2FF)),
    MOONSHOT(R.drawable.provider_logo_kimi, Color(0xFF596427), Color(0xFFD0DE91)),
    MINIMAX(R.drawable.provider_logo_minimax, Color(0xFF9B3162), Color(0xFFFFADCD)),
    DOUBAO(R.drawable.model_logo_doubao, Color(0xFF00666D), Color(0xFF80DCE2)),
    XAI(R.drawable.model_logo_grok, Color(0xFF394B5E), Color(0xFFC6D6E8)),
    META(R.drawable.model_logo_meta, Color(0xFF095EA6), Color(0xFF98CAFF)),
    MISTRAL(R.drawable.model_logo_mistral, Color(0xFF904F00), Color(0xFFFFC472)),
    OPENROUTER(R.drawable.provider_logo_openrouter, Color(0xFF514A88), Color(0xFFC8BFFF)),
    SILICONFLOW(R.drawable.provider_logo_siliconflow, Color(0xFF514A88), Color(0xFFC8BFFF)),
    STEPFUN(R.drawable.provider_logo_stepfun, Color(0xFF3056A6), Color(0xFFADC6FF)),
    MIMO(R.drawable.provider_logo_mimo, Color(0xFF904F00), Color(0xFFFFC472)),
    HUNYUAN(R.drawable.model_logo_hunyuan, Color(0xFF095EA6), Color(0xFF98CAFF)),
    YI(R.drawable.model_logo_yi, Color(0xFF6741A5), Color(0xFFD1B7FF)),
    OLLAMA(R.drawable.ic_llm_ollama, Color(0xFF4F6051), Color(0xFFB9D6BC), fullColor = false),
    GENERIC(R.drawable.ic_llm_generic, Color(0xFF555C70), Color(0xFFC6CDE2), fullColor = false),
}

// Delimit families so short names such as o1, seed and yi do not match unrelated words.
private val modelFamilies = listOf(
    LlmBrand.OPENAI to "(?:gpt|chatgpt|dall-e|codex|openai|o[134](?![0-9]))",
    LlmBrand.CLAUDE to "claude",
    LlmBrand.GEMINI to "(?:gemini|imagen)",
    LlmBrand.GEMMA to "gemma",
    LlmBrand.DEEPSEEK to "deepseek",
    LlmBrand.QWEN to "(?:qwen|qwq|qvq|tongyi)",
    LlmBrand.ZAI to "(?:glm[-_]?[45]|z[.]ai|zai)",
    LlmBrand.CHATGLM to "(?:glm|chatglm|zhipu)",
    LlmBrand.MOONSHOT to "(?:kimi|moonshot)",
    LlmBrand.MINIMAX to "(?:minimax|abab)",
    LlmBrand.DOUBAO to "(?:doubao|seed|ep(?=-))",
    LlmBrand.XAI to "grok",
    LlmBrand.META to "llama",
    LlmBrand.MISTRAL to "(?:mistral|mixtral|codestral|pixtral)",
    LlmBrand.STEPFUN to "(?:stepfun|step[-_]?[0-9])",
    LlmBrand.MIMO to "mimo",
    LlmBrand.HUNYUAN to "hunyuan",
    LlmBrand.YI to "yi",
).map { (brand, family) -> brand to Regex("(?<![a-z0-9])$family(?=$|[^a-z]|[0-9])") }

private fun modelFamily(value: String?): LlmBrand? {
    val normalized = value?.trim()?.lowercase(Locale.ROOT) ?: return null
    // Prefer the model over an optional gateway/vendor namespace (e.g. openai/claude-sonnet).
    val leaf = normalized.substringAfterLast('/')
    return modelFamilies.firstOrNull { it.second.containsMatchIn(leaf) }?.first
        ?: modelFamilies.firstOrNull { it.second.containsMatchIn(normalized) }?.first
}

private fun providerHost(value: String?): String? {
    val input = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return runCatching {
        URI(if (input.contains("://") || input.startsWith("//")) input else "//$input")
            .host?.lowercase(Locale.ROOT)?.trimEnd('.')
    }.getOrNull()
}

// Match actual host boundaries, never URL paths, credentials or suffix-spoofed domains.
private val providerDomains = listOf(
    LlmBrand.OPENROUTER to listOf("openrouter.ai"),
    LlmBrand.SILICONFLOW to listOf("siliconflow.cn", "siliconflow.com"),
    LlmBrand.BAILIAN to listOf("dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com", "aliyun.com", "bailian.cn"),
    LlmBrand.ANTHROPIC to listOf("anthropic.com"),
    LlmBrand.OPENAI to listOf("openai.com"),
    LlmBrand.GEMINI to listOf("generativelanguage.googleapis.com", "aiplatform.googleapis.com", "gemini.google.com"),
    LlmBrand.DEEPSEEK to listOf("deepseek.com"),
    LlmBrand.ZAI to listOf("bigmodel.cn", "z.ai", "zhipuai.cn"),
    LlmBrand.MOONSHOT to listOf("moonshot.cn", "moonshot.ai", "kimi.com"),
    LlmBrand.MINIMAX to listOf("minimaxi.com", "minimax.io", "minimax.chat"),
    LlmBrand.DOUBAO to listOf("volces.com", "volcengine.com", "doubao.com"),
    LlmBrand.STEPFUN to listOf("stepfun.com", "stepfun.ai"),
    LlmBrand.MIMO to listOf("xiaomimimo.com", "mimo.xiaomi.com"),
    LlmBrand.HUNYUAN to listOf("hunyuan.tencent.com", "hunyuan.cloud.tencent.com"),
    LlmBrand.YI to listOf("lingyiwanwu.com", "01.ai"),
    LlmBrand.XAI to listOf("x.ai"),
    LlmBrand.META to listOf("meta.ai", "llama.com"),
    LlmBrand.MISTRAL to listOf("mistral.ai"),
    LlmBrand.OLLAMA to listOf("ollama.com", "localhost", "127.0.0.1", "[::1]", "ollama", "lmstudio", "vllm"),
    LlmBrand.QWEN to listOf("qwen.ai"),
)

private val providerNames = listOf(
    LlmBrand.OPENROUTER to "openrouter",
    LlmBrand.SILICONFLOW to "(?:siliconflow|硅基)",
    LlmBrand.BAILIAN to "(?:dashscope|bailian|百炼|aliyun)",
    LlmBrand.ANTHROPIC to "anthropic",
    LlmBrand.OPENAI to "openai",
    LlmBrand.GEMINI to "gemini",
    LlmBrand.DEEPSEEK to "deepseek",
    LlmBrand.ZAI to "(?:bigmodel|z[.]ai|zai|zhipu|智谱)",
    LlmBrand.MOONSHOT to "(?:moonshot|kimi|月之暗面)",
    LlmBrand.MINIMAX to "minimaxi?",
    LlmBrand.DOUBAO to "(?:volces|volcengine|doubao|豆包|火山)",
    LlmBrand.STEPFUN to "(?:stepfun|阶跃)",
    LlmBrand.MIMO to "(?:mimo|xiaomimimo)",
    LlmBrand.HUNYUAN to "(?:hunyuan|混元)",
    LlmBrand.YI to "(?:lingyiwanwu|01[.]ai)",
    LlmBrand.XAI to "(?:x[ .-]?ai|grok)",
    LlmBrand.META to "meta",
    LlmBrand.MISTRAL to "mistral",
    LlmBrand.OLLAMA to "(?:ollama|localhost|127[.]0[.]0[.]1|\\[::1\\]|lm[ -]?studio|vllm)",
).map { (brand, name) -> brand to Regex("(?<![a-z0-9])$name(?![a-z0-9])") }

private fun providerIdentity(hostOrUrl: String?, displayName: String?): LlmBrand? {
    val host = providerHost(hostOrUrl)
    if (host != null) {
        providerDomains.firstOrNull { (_, domains) -> domains.any { host == it || host.endsWith(".$it") } }
            ?.let { return it.first }
    }
    val name = displayName.orEmpty().trim().lowercase(Locale.ROOT)
    return providerNames.firstOrNull { it.second.containsMatchIn(name) }?.first ?: modelFamily(name)
}

internal fun resolveProviderBrand(
    protocol: String?, hostOrUrl: String? = null, displayName: String? = null, noAuth: Boolean = false,
): LlmBrand = providerIdentity(hostOrUrl, displayName) ?: when (protocol?.trim()?.lowercase(Locale.ROOT)) {
    "anthropic" -> LlmBrand.ANTHROPIC
    "gemini" -> LlmBrand.GEMINI
    "openai-responses" -> LlmBrand.OPENAI
    "plugin" -> LlmBrand.GENERIC
    else -> if (noAuth) LlmBrand.OLLAMA else LlmBrand.GENERIC
}

internal fun resolveProviderBrand(connection: ProviderConnection): LlmBrand =
    resolveProviderBrand(connection.protocol, connection.baseUrl, connection.displayName, connection.noAuth)

internal fun resolveModelBrand(
    modelId: String?, label: String? = null, providerName: String? = null, baseUrl: String? = null,
    protocol: String? = null, noAuth: Boolean = false,
): LlmBrand = modelFamily(modelId) ?: modelFamily(label)
    ?: resolveProviderBrand(protocol, baseUrl, providerName, noAuth)

internal fun resolveModelBrand(connection: ProviderConnection, model: EnabledModel): LlmBrand =
    resolveModelBrand(model.modelId, model.label, connection.displayName, model.endpointFor(connection), model.protocolFor(connection), connection.noAuth)

internal fun resolveModelBrand(catalog: ProviderCatalog, ref: ModelRef?): LlmBrand {
    if (ref == null) return LlmBrand.GENERIC
    val provider = catalog.providers.firstOrNull { it.connection.providerId == ref.providerId }
        ?: return resolveModelBrand(ref.modelId)
    val model = provider.models.firstOrNull { it.modelId == ref.modelId }
    return if (model != null) resolveModelBrand(provider.connection, model)
    else resolveModelBrand(ref.modelId, providerName = provider.connection.displayName,
        baseUrl = provider.connection.baseUrl, protocol = provider.connection.protocol, noAuth = provider.connection.noAuth)
}

