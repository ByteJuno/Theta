package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.transport.*
import io.github.bytejuno.thetacore.chat.ProviderSettingsForm
import io.github.bytejuno.thetacore.plugin.ProviderTemplateProtocol
import kotlinx.serialization.json.*
import java.util.Locale
import java.util.UUID

internal data class HeaderDraft(val id: String = UUID.randomUUID().toString(), val key: String = "", val value: String = "")
internal data class HeaderValidation(val headers: Map<String, String>?, val error: Int? = null)
internal fun validateHeaderDrafts(rows: List<HeaderDraft>): HeaderValidation {
    val reserved = setOf("authorization", "x-api-key", "x-goog-api-key", "host", "content-length", "content-type",
        "transfer-encoding", "connection", "accept-encoding", "accept", "anthropic-version")
    if (rows.any { it.key.trim().lowercase(Locale.ROOT) in reserved })
        return HeaderValidation(null, R.string.provider_header_reserved_error)
    if (rows.map { it.key.trim().lowercase(Locale.ROOT) }.distinct().size != rows.size)
        return HeaderValidation(null, R.string.provider_header_invalid_error)
    return try { HeaderValidation(validateCustomHeaders(rows.associate { it.key to it.value })) }
    catch (_: IllegalArgumentException) { HeaderValidation(null, R.string.provider_header_invalid_error) }
}
internal fun validVersionDraft(value: String) = runCatching { validateAnthropicVersion(value) }.isSuccess
internal fun isNativeProtocol(protocol: String) = protocol in setOf(ProviderTemplateProtocol.ANTHROPIC.wire, ProviderTemplateProtocol.GEMINI.wire)
internal fun hasCompatOptions(protocol: String) = protocol in setOf(ProviderTemplateProtocol.OPENAI_CHAT.wire, ProviderTemplateProtocol.OPENAI_RESPONSES.wire)
internal fun ProviderSettingsForm.providerCompat() = OpenAiChatConfig.Compat(
    maxTokensField = maxTokensField, reasoningField = reasoningField.ifEmpty { null }, replayReasoning = replayReasoning,
    streamUsage = streamUsage, explicitCacheControl = explicitCacheControl, supportsImageInput = supportsImageInput, schemaProfile = schemaProfile,
)
internal fun ProviderSettingsForm.withCompat(c: OpenAiChatConfig.Compat) = copy(
    maxTokensField = c.maxTokensField, reasoningField = c.reasoningField.orEmpty(), replayReasoning = c.replayReasoning,
    streamUsage = c.streamUsage, explicitCacheControl = c.explicitCacheControl, supportsImageInput = c.supportsImageInput, schemaProfile = c.schemaProfile,
)
internal fun OpenAiChatConfig.Compat.withCapabilities(images: Boolean = supportsImageInput, schema: SchemaProfile = schemaProfile) =
    OpenAiChatConfig.Compat(maxTokensField, reasoningField, replayReasoning, streamUsage, schema, explicitCacheControl, images)
internal fun BuiltinProviderPreset.models() = starterModels.map { starter ->
    EnabledModel(starter.modelId, starter.alias, chat = starter.chat, image = starter.image,
        contextWindow = starter.contextWindow,
        parameters = OpenAiParameters(maxOutputTokens = starter.maxOutputTokens), reasoningLevels = starter.reasoningLevels,
        compat = if (!starter.supportsImageInput && compat.supportsImageInput) compat.withCapabilities(images = false) else null)
}
internal val BuiltinProviderCategory.label: Int get() = when (this) {
    BuiltinProviderCategory.GLOBAL -> R.string.provider_category_global
    BuiltinProviderCategory.CHINA -> R.string.provider_category_china
    BuiltinProviderCategory.LOCAL -> R.string.provider_category_local
}
internal fun ProviderSettingsForm.draftConnection(
    protocol: String,
    headers: Map<String, String>,
    version: String,
    enabled: Boolean,
    extraBodyJson: String? = null,
) = ProviderConnection(profileId ?: "draft", profileName.trim(), endpoint.trim(), protocol, noAuth, providerCompat(),
    headers, validateAnthropicVersion(version), enabled, extraBodyJson = extraBodyJson?.takeIf { it.isNotBlank() })
internal fun ProviderSettingsForm.canTest(secret: String) = targetHost != null &&
    (noAuth || if (secret.isNotEmpty()) validApiKey(secret) else canReuseKey)

internal val contextPresets = listOf(
    R.string.model_context_32k to 32_768, R.string.model_context_128k to 128_000, R.string.model_context_200k to 200_000,
    R.string.model_context_256k to 256_000, R.string.model_context_400k to 400_000, R.string.model_context_1m to 1_000_000,
)
internal fun validContextDraft(value: String) = value.isBlank() || value.toIntOrNull()?.let { it in 1_024..10_000_000 } == true
internal fun validOutputDraft(value: String) = value.isBlank() || value.toIntOrNull()?.let { it > 0 } == true
internal fun validDecimalDraft(value: String, maximum: Double) = value.isBlank() ||
    value.toDoubleOrNull()?.let { it.isFinite() && it in 0.0..maximum } == true
internal fun validExtraBodyDraft(value: String, protocol: String? = null, reasoningField: String? = null) =
    io.github.bytejuno.thetacore.agent.provider.CustomBodyFilter.parseJsonObject(value, protocol, reasoningField) is
        io.github.bytejuno.thetacore.agent.provider.CustomBodyFilter.ParseResult.Valid
internal fun stopDraft(values: List<String>) = values.joinToString("\n")
internal fun parseStops(value: String) = value.lines().filter { it.isNotEmpty() }
internal fun validStops(value: String) = parseStops(value).let { it.size <= 16 && it.all { s -> s.length <= 4096 } }
internal fun levelsDraft(values: List<String>?) = values?.joinToString(", " ).orEmpty()
internal fun parseLevels(value: String): List<String>? = if (value.isBlank()) null else value.split(',').map { it.trim() }
internal fun validLevels(value: String) = parseLevels(value)?.let { levels ->
    levels.size <= 16 && levels.distinct().size == levels.size && levels.all { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) }
} ?: true
internal fun probeErrorLabel(error: String) = if (error == "PROBE_TIMEOUT") R.string.model_probe_timeout else R.string.model_probe_failure
internal fun failedProbeResult() = ModelProbeResult(ProbeStatus.FAIL, ProbeStatus.SKIPPED, ProbeStatus.SKIPPED, 0, "PROBE_FAILED")
internal fun modelsFailureText(failure: ModelsRequestException.Failure): Int = when (failure) {
    ModelsRequestException.Failure.INVALID_SETTINGS -> R.string.chat_models_invalid_settings
    ModelsRequestException.Failure.HTTP -> R.string.chat_models_http_failed
    ModelsRequestException.Failure.TIMEOUT -> R.string.chat_models_timeout
    ModelsRequestException.Failure.NETWORK -> R.string.chat_models_network_failed
    ModelsRequestException.Failure.INVALID_RESPONSE, ModelsRequestException.Failure.TOO_LARGE -> R.string.chat_models_invalid_response
}

internal data class ModelGenerationDraft(
    val temperature: String, val topP: String, val parallel: Boolean?, val stops: String,
    val levels: String, val system: String, val extra: String,
) {
    fun resolved(model: EnabledModel, protocol: String, reasoningField: String? = null): EnabledModel? {
        if (!validDecimalDraft(temperature, if (protocol == ProviderTemplateProtocol.ANTHROPIC.wire) 1.0 else 2.0) ||
            !validDecimalDraft(topP, 1.0) || !validStops(stops) || !validLevels(levels) ||
            !validExtraBodyDraft(extra, protocol, reasoningField) || system.length > MAX_SYSTEM_PROMPT_CHARS) return null
        return runCatching { model.copy(
            parameters = OpenAiParameters(model.parameters.maxOutputTokens, temperature.toDoubleOrNull(), topP.toDoubleOrNull(),
                model.parameters.reasoningLevel, parallel,
                if (protocol == ProviderTemplateProtocol.OPENAI_RESPONSES.wire) emptyList() else parseStops(stops)),
            reasoningLevels = if (levels == levelsDraft(model.reasoningLevels)) model.reasoningLevels else parseLevels(levels),
            systemPrompt = system.takeIf { it.isNotBlank() }, extraBodyJson = extra.takeIf { it.isNotBlank() },
        ) }.getOrNull()
    }
    companion object {
        fun from(model: EnabledModel) = ModelGenerationDraft(model.parameters.temperature?.toString().orEmpty(),
            model.parameters.topP?.toString().orEmpty(), model.parameters.parallelToolCalls, stopDraft(model.parameters.stopSequences),
            levelsDraft(model.reasoningLevels), model.systemPrompt.orEmpty(), model.extraBodyJson.orEmpty())
    }
}
internal val ProbeStatus.label: Int get() = when (this) {
    ProbeStatus.PASS -> R.string.model_probe_pass
    ProbeStatus.FAIL -> R.string.model_probe_fail
    ProbeStatus.SKIPPED -> R.string.model_probe_skipped
}
