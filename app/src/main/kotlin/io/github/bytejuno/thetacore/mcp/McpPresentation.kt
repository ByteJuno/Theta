package io.github.bytejuno.thetacore.mcp

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.McpPreset

internal fun McpConnectionView.stateText(): Int = when (state) {
    "login_required", "oauth_available" -> R.string.mcp_oauth_required
    "recovery_blocked" -> R.string.mcp_recovery_blocked
    "ready" -> R.string.mcp_ready
    "on_demand" -> R.string.mcp_on_demand
    "refreshing" -> R.string.mcp_refreshing
    "failed" -> R.string.mcp_refresh_failed
    else -> R.string.mcp_disabled
}
internal fun McpPreset.requiresOAuth() = auth == "oauth"
internal fun McpConnectionView.usesOAuth() = oauthClient != null || state == "oauth_available"
internal fun McpPreset.isNoAuth() = auth == "none"
internal fun McpPreset.isApiKey() = auth == "apiKey"
internal fun McpConnectionView.isApiKey() = header == mcpHeader(true)
internal fun mcpHeader(apiKey: Boolean) = if (apiKey) "X-API-Key" else "Authorization"
