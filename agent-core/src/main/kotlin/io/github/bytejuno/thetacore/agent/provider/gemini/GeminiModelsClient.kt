package io.github.bytejuno.thetacore.agent.provider.gemini

import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiModelsClient
import io.github.bytejuno.thetacore.agent.transport.ModelAuthentication
import okhttp3.OkHttpClient

/** Bounded native models discovery with pageToken and generation capability filtering. */
class GeminiModelsClient {
    private val delegate = OpenAiModelsClient(OkHttpClient(), ModelAuthentication.GEMINI)
    suspend fun fetch(baseUrl: String, credentials: Credentials) = delegate.fetch(baseUrl, credentials)
    suspend fun fetch(baseUrl: String, credentials: Credentials,
        customHeaders: Map<String, String> = emptyMap(), anthropicVersion: String? = null) =
        delegate.fetch(baseUrl, credentials, customHeaders, anthropicVersion)
    suspend fun fetchCatalog(baseUrl: String, credentials: Credentials) = delegate.fetchCatalog(baseUrl, credentials)
    suspend fun fetchCatalog(baseUrl: String, credentials: Credentials,
        customHeaders: Map<String, String> = emptyMap(), anthropicVersion: String? = null) =
        delegate.fetchCatalog(baseUrl, credentials, customHeaders, anthropicVersion)
}
