package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.provider.anthropic.AnthropicModelsClient
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiModelsClient

internal fun providerModelsFetcher(protocol: String, customHeaders: Map<String, String> = emptyMap(),
    anthropicVersion: String? = null): suspend (String, Credentials) -> List<String> = when (protocol) {
    "anthropic" -> { base, auth -> AnthropicModelsClient().fetch(base, auth, customHeaders, anthropicVersion) }
    "gemini" -> { base, auth -> io.github.bytejuno.thetacore.agent.provider.gemini.GeminiModelsClient().fetch(base, auth, customHeaders, anthropicVersion) }
    "openai-chat", "openai-responses" -> { base, auth -> OpenAiModelsClient().fetch(base, auth, customHeaders, anthropicVersion) }
    else -> throw IllegalArgumentException("Protocol is not enabled")
}
