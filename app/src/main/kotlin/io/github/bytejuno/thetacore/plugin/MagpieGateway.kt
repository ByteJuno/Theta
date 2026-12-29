package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.SettingsPage as PluginSettingsPage

internal const val MAGPIE_ID = "io.github.bytejuno.theta.plugin.magpie"

internal fun magpieSettingsPage(
    pluginId: String?, available: Boolean, pages: () -> List<PluginSettingsPage>,
): PluginSettingsPage? {
    if (!available || pluginId != MAGPIE_ID) return null
    return pages().singleOrNull { page ->
        runCatching { page.id == "magpie_gateway_settings" && page.showInHostSettings }.getOrDefault(false)
    }
}
