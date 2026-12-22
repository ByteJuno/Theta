package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.provider.anthropic.AnthropicModelsClient
import io.github.bytejuno.thetacore.agent.provider.gemini.GeminiModelsClient
import io.github.bytejuno.thetacore.agent.provider.openai.DiscoveredModel
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiModelsClient

internal fun providerModelsCatalogFetcher(protocol: String, customHeaders: Map<String, String> = emptyMap(),
    anthropicVersion: String? = null): suspend (String, Credentials) -> List<DiscoveredModel> = when (protocol) {
    "anthropic" -> { base, auth -> AnthropicModelsClient().fetchCatalog(base, auth, customHeaders, anthropicVersion) }
    "gemini" -> { base, auth -> GeminiModelsClient().fetchCatalog(base, auth, customHeaders, anthropicVersion) }
    "openai-chat", "openai-responses" -> { base, auth -> OpenAiModelsClient().fetchCatalog(base, auth, customHeaders, anthropicVersion) }
    else -> throw IllegalArgumentException("Protocol is not enabled")
}

internal fun providerModelsFetcher(protocol: String, customHeaders: Map<String, String> = emptyMap(),
    anthropicVersion: String? = null): suspend (String, Credentials) -> List<String> {
    val fetcher = providerModelsCatalogFetcher(protocol, customHeaders, anthropicVersion)
    return { base, auth -> fetcher(base, auth).map { it.id } }
}
