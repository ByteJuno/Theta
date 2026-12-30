package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.provider.gemini.VertexEndpoint
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal val modelProtocols = setOf("openai-chat", "openai-responses", "anthropic", "gemini")

/** A connection owns credentials. A model may select a different API path on that origin only. */
internal fun modelEndpointAllowed(base: String, endpoint: String): Boolean {
    if (endpoint.isBlank() || endpoint.length > 2048 || endpoint.any { it.isWhitespace() || it.isISOControl() }) return false
    if (!endpoint.startsWith("https://", ignoreCase = true) && !endpoint.startsWith("http://", ignoreCase = true)) return false
    if (endpoint.substringAfter("://").substringBefore('/').isEmpty()) return false
    val origin = base.toHttpUrlOrNull() ?: return false
    val url = endpoint.toHttpUrlOrNull() ?: return false
    return url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port &&
        url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null &&
        '\\' !in endpoint && '@' !in endpoint.substringAfter("://").substringBefore('/') &&
        VertexEndpoint.parse(url.toString().trimEnd('/')) == null
}

internal fun EnabledModel.routeAllowed(protocol: String, endpoint: String, noAuth: Boolean): Boolean {
    val effective = protocolOverride ?: protocol
    if (effective !in modelProtocols || (effective == "anthropic" && image)) return false
    if (noAuth && isNativeProtocol(effective)) return false
    if (protocolOverride == null && baseUrlOverride == null) return true
    if (protocol !in modelProtocols || VertexEndpoint.parse(endpoint) != null) return false
    return baseUrlOverride == null || modelEndpointAllowed(endpoint, baseUrlOverride)
}

internal fun EnabledModel.needsNewKey(baseUrl: String, saved: EnabledModel?): Boolean =
    baseUrlOverride != null && baseUrlOverride != baseUrl && baseUrlOverride != saved?.baseUrlOverride

/** Carry over only options the new adapter understands. An empty list means explicitly off. */
internal fun EnabledModel.forProtocolChange(protocol: String, levels: List<String>? = reasoningLevels): EnabledModel {
    if (!isNativeProtocol(protocol)) return this
    val allowed = protocolReasoningLevelOptions(protocol)
    val kept = if (levels.isNullOrEmpty()) levels else levels.filter { it in allowed }.ifEmpty { null }
    val effort = parameters.reasoningLevel?.takeIf { it in allowed && (kept == null || it in kept) }
    return copy(reasoningLevels = kept, parameters = anthropicParameters(parameters, effort = effort))
}
