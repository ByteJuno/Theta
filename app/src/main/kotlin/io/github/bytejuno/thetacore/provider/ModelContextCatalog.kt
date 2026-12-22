package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.provider.openai.DiscoveredModel
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiParameters
import io.github.bytejuno.thetacore.plugin.ProviderTemplate
import java.util.Locale

internal const val MIN_CONTEXT_WINDOW = 1_024
internal const val MAX_CONTEXT_WINDOW = 10_000_000

private val contextSuffixRegex = Regex("""(?:^|[-_/])(\d{1,4})([km])(?:$|[-_/:])""")
private val oSeriesBoundaryRegex = Regex("""(?:^|[-_/])o[134](?:$|[-_./])""")
private val trailingTagRegex = Regex("""(?::(?:free|thinking|exacto|extended|beta|latest)|@[^/]+)$""")

private val presetContextWindows: Map<String, Int> by lazy {
    buildMap {
        for (preset in BuiltinProviderPresets.all) {
            for (starter in preset.starterModels) {
                val window = starter.contextWindow ?: continue
                if (!starter.chat || starter.modelId.equals("local-model", ignoreCase = true)) continue
                putIfAbsent(starter.modelId.lowercase(Locale.ROOT), window)
            }
        }
    }
}

private val contextErrorPatterns: List<Regex> = listOf(
    Regex("""maximum context (?:length|window|size) (?:is|of) ([0-9,]+)""", RegexOption.IGNORE_CASE),
    Regex("""tokens?\s*>\s*([0-9,]+)\s+maximum""", RegexOption.IGNORE_CASE),
    Regex("""maximum number of tokens allowed\s*\(?([0-9,]+)\)?""", RegexOption.IGNORE_CASE),
    Regex("""input length should be\s*\[\s*\d+\s*,\s*([0-9,]+)\s*\]""", RegexOption.IGNORE_CASE),
    Regex(
        """(?:model token limit|maximum input (?:length|tokens?)|max context(?:\s*(?:length|window|tokens?))?|context window(?:\s*limit)?)\s*(?:is|of|:|\()?\s*([0-9,]+)""",
        RegexOption.IGNORE_CASE,
    ),
    Regex(
        """exceed(?:s|ed)\s+(?:the\s+)?(?:model(?:'s)?\s+)?(?:maximum\s+)?(?:context|input|prompt)\s+(?:length|window|size|limit|tokens?)\s*(?:of|is|:|\()?\s*([0-9,]+)""",
        RegexOption.IGNORE_CASE,
    ),
)

private fun normalizeModelIdForLookup(modelId: String): String =
    modelId.trim()
        .substringAfterLast('/')
        .lowercase(Locale.ROOT)
        .replace(trailingTagRegex, "")
        .trim()

/** Best-effort Layer 2 fallback matching well-known model families and explicit K/M suffixes. */
internal fun inferKnownContextWindow(modelId: String): Int? {
    val normalized = normalizeModelIdForLookup(modelId)
    if (normalized.isEmpty()) return null

    contextSuffixRegex.findAll(normalized).lastOrNull()?.let { match ->
        val amount = match.groupValues[1].toIntOrNull() ?: return@let
        val unit = match.groupValues[2]
        val tokens = when (unit) {
            "k" -> if (amount in 4..1000) amount * 1_000 else null
            "m" -> if (amount in 1..2) amount * 1_000_000 else null
            else -> null
        }
        if (tokens != null && tokens in MIN_CONTEXT_WINDOW..MAX_CONTEXT_WINDOW) return tokens
    }

    presetContextWindows[normalized]?.let { return it }

    return when {
        // OpenAI
        normalized.contains("gpt-6") -> 1_000_000
        normalized.contains("gpt-5") -> 400_000
        normalized.contains("gpt-4.1") || normalized.contains("gpt-4-1") -> 1_000_000
        normalized.contains("gpt-4o") || normalized.contains("gpt-4-turbo") || normalized.contains("gpt-4.5") -> 128_000
        normalized.contains("codex-mini") || oSeriesBoundaryRegex.containsMatchIn(normalized) -> 200_000

        // Anthropic
        normalized.contains("claude-opus-4") ||
            normalized.contains("claude-sonnet-4") ||
            normalized.contains("claude-haiku-4") ||
            normalized.contains("claude-4") ||
            normalized.contains("claude-3-7") ||
            normalized.contains("claude-3.7") ||
            normalized.contains("claude-3-5") ||
            normalized.contains("claude-3.5") ||
            normalized.contains("claude-3-") -> 200_000

        // Google Gemini
        normalized.contains("gemini-1.5-pro") || normalized.contains("gemini-1-5-pro") -> 2_000_000
        normalized.contains("gemini-4") ||
            normalized.contains("gemini-3") ||
            normalized.contains("gemini-2") ||
            normalized.contains("gemini-1.5") ||
            normalized.contains("gemini-1-5") ||
            normalized.contains("gemini-exp") -> 1_000_000

        // DeepSeek
        normalized.contains("deepseek") &&
            !normalized.contains("deepseek-coder-1.3b") &&
            !normalized.contains("deepseek-coder-6.7b") &&
            !normalized.contains("deepseek-coder-33b") -> 128_000

        // xAI Grok
        normalized.contains("grok-4") -> 256_000
        normalized.contains("grok-3") || normalized.contains("grok-2") -> 131_072

        // Alibaba Qwen / QwQ
        normalized.contains("qwen-long") || normalized.contains("qwen-plus") || normalized.contains("qwen-turbo") -> 1_000_000
        normalized.contains("qwen3") ||
            normalized.contains("qwen-3") ||
            normalized.contains("qwen2.5") ||
            normalized.contains("qwen2-5") ||
            normalized.contains("qwen-max") ||
            normalized.contains("qwq") ||
            normalized.contains("qwen-vl") -> 128_000

        // Moonshot / Kimi
        normalized.contains("kimi-k2") || normalized.contains("kimi-k3") || normalized.contains("kimi-latest") -> 256_000

        // Zhipu / Z.AI GLM
        normalized.contains("glm-4-long") -> 1_000_000
        normalized.contains("glm-5") ||
            normalized.contains("glm-4.7") ||
            normalized.contains("glm-4.6") ||
            normalized.contains("glm-4.5") ||
            normalized.contains("glm-4-plus") ||
            normalized.contains("glm-4-air") ||
            normalized.contains("glm-4-flash") -> 128_000

        // Doubao / Seed
        normalized.contains("doubao-seed") || normalized.contains("doubao-1-5") || normalized.contains("doubao-1.5") -> 256_000

        // MiniMax
        normalized.contains("minimax-m1") || normalized.contains("minimax-text-01") -> 1_000_000
        normalized.contains("minimax-m2") -> 200_000

        // Xiaomi MiMo
        normalized.contains("mimo-v2") -> 256_000

        // StepFun
        normalized.contains("step-2-mini") || normalized.contains("step-1-flash") || normalized.contains("step-1o") -> 32_000
        normalized.contains("step-2") -> 16_000

        // Meta Llama / Mistral / Gemma
        normalized.contains("llama-4") || normalized.contains("llama4") -> 1_000_000
        normalized.contains("llama-3.3") ||
            normalized.contains("llama-3.2") ||
            normalized.contains("llama-3.1") ||
            normalized.contains("llama3.3") ||
            normalized.contains("llama3.2") ||
            normalized.contains("llama3.1") -> 128_000
        normalized.contains("mistral-large") ||
            normalized.contains("codestral") ||
            normalized.contains("pixtral") ||
            normalized.contains("ministral") -> 128_000
        normalized.contains("gemma-3") || normalized.contains("gemma3") -> 128_000

        else -> null
    }
}

/** Priority: remote API metadata -> provider template -> built-in family catalog. */
internal fun resolveAutoContextWindow(
    modelId: String,
    discovered: DiscoveredModel? = null,
    templateWindow: Int? = null,
): Int? = discovered?.contextWindow?.takeIf { it in MIN_CONTEXT_WINDOW..MAX_CONTEXT_WINDOW }
    ?: templateWindow?.takeIf { it in MIN_CONTEXT_WINDOW..MAX_CONTEXT_WINDOW }
    ?: inferKnownContextWindow(modelId)

internal fun buildImportedModel(
    id: String,
    discovered: DiscoveredModel? = null,
    template: ProviderTemplate? = null,
): EnabledModel {
    val base = anthropicTemplateModel(template, id)
    val alias = base.alias ?: discovered?.displayName?.takeIf(::validProfileDisplayName)
    val contextWindow = resolveAutoContextWindow(id, discovered, base.contextWindow)
    val currentParams = base.parameters
    val maxOutput = currentParams.maxOutputTokens ?: discovered?.maxOutputTokens?.takeIf { it > 0 }
    val params = if (maxOutput != currentParams.maxOutputTokens) {
        OpenAiParameters(
            maxOutputTokens = maxOutput,
            temperature = currentParams.temperature,
            topP = currentParams.topP,
            reasoningLevel = currentParams.reasoningLevel,
            parallelToolCalls = currentParams.parallelToolCalls,
            stopSequences = currentParams.stopSequences,
        )
    } else {
        currentParams
    }
    return base.copy(alias = alias, contextWindow = contextWindow, parameters = params)
}

/** Backfill missing metadata from remote discovery without overwriting explicit user values. */
internal fun backfillDiscoveredModelMetadata(
    models: List<EnabledModel>,
    discoveredById: Map<String, DiscoveredModel>,
): List<EnabledModel> = models.map { model ->
    val remote = discoveredById[model.modelId]
    val nextContext = model.contextWindow ?: resolveAutoContextWindow(model.modelId, remote)
    val currentParams = model.parameters
    val nextOutput = currentParams.maxOutputTokens ?: remote?.maxOutputTokens?.takeIf { it > 0 }
    if (nextContext == model.contextWindow && nextOutput == currentParams.maxOutputTokens) {
        model
    } else {
        val nextParams = if (nextOutput != currentParams.maxOutputTokens) {
            OpenAiParameters(
                maxOutputTokens = nextOutput,
                temperature = currentParams.temperature,
                topP = currentParams.topP,
                reasoningLevel = currentParams.reasoningLevel,
                parallelToolCalls = currentParams.parallelToolCalls,
                stopSequences = currentParams.stopSequences,
            )
        } else {
            currentParams
        }
        model.copy(contextWindow = nextContext, parameters = nextParams)
    }
}

/** Layer 3: Extract a provider-reported context limit from a CONTEXT_TOO_LONG error message. */
internal fun parseContextWindowFromError(detail: String?): Int? {
    val text = detail?.takeIf { it.isNotBlank() } ?: return null
    for (pattern in contextErrorPatterns) {
        val raw = pattern.find(text)?.groupValues?.getOrNull(1)?.replace(",", "") ?: continue
        val parsed = raw.toLongOrNull() ?: continue
        if (parsed in MIN_CONTEXT_WINDOW.toLong()..MAX_CONTEXT_WINDOW.toLong()) return parsed.toInt()
    }
    return null
}
