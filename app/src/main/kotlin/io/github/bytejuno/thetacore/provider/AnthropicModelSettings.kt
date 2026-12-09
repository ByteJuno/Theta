package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiParameters
import io.github.bytejuno.thetacore.plugin.ProviderTemplate

internal fun anthropicTemplateModel(template: ProviderTemplate?, id: String): EnabledModel {
    val model = template?.models?.firstOrNull { it.id == id }
    return EnabledModel(id, alias = model?.displayName, parameters = model?.parameters() ?: OpenAiParameters(),
        reasoningLevels = model?.reasoningLevels?.toList(),
        contextWindow = model?.contextWindow?.takeIf { it in 1_024L..10_000_000L }?.toInt())
}

internal fun anthropicParameters(value: OpenAiParameters, maxTokens: Int? = value.maxOutputTokens,
    effort: String? = value.reasoningLevel) = OpenAiParameters(maxTokens, value.temperature, value.topP,
    effort, value.parallelToolCalls, value.stopSequences)

/** An explicit selection can retry a previously rejected parameter on a future run. */
internal fun EnabledModel.withSelectedReasoningLevel(level: String?) = copy(
    parameters = anthropicParameters(parameters, effort = level),
    reasoningLevels = if (level != null && reasoningLevels?.isEmpty() == true) null else reasoningLevels,
)

internal enum class AnthropicEffort(val wire: String?, val label: Int) {
    DEFAULT(null, R.string.anthropic_effort_default),
    LOW("low", R.string.anthropic_effort_low),
    MEDIUM("medium", R.string.anthropic_effort_medium),
    HIGH("high", R.string.anthropic_effort_high),
    MAX("max", R.string.anthropic_effort_max),
}
