package io.github.bytejuno.thetacore.ui.plugins

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.ManagedPlugin
import io.github.bytejuno.thetacore.plugin.SelectedPluginData
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.plugin.script.ManagedScriptEntry

internal data class PluginIconSpec(
    val id: String,
    val type: MarketPluginType,
    val version: Long? = null,
    val preview: String? = null,
) {
    companion object {
        fun code(plugin: ManagedPlugin, preview: String? = null) = PluginIconSpec(
            plugin.manifest.id, if (plugin.embeddedHook == null) MarketPluginType.CODE else MarketPluginType.HOOK,
            plugin.manifest.versionCode, preview = preview,
        )
        fun data(id: String, selection: SelectedPluginData?, preview: String? = null) =
            PluginIconSpec(id, MarketPluginType.DATA, selection?.state?.version, preview = preview)
        fun script(entry: ManagedScriptEntry, preview: String? = null) =
            PluginIconSpec(entry.id, MarketPluginType.SCRIPT, entry.versionCode.takeIf { entry.isZipPackage }, preview = preview)
    }

    val fallback get() = when (id) {
        "io.github.bytejuno.theta.plugin.coloros" -> R.drawable.ic_theta_coloros
        "io.github.bytejuno.theta.plugin.coloroswakeup" -> R.drawable.ic_theta_wakeup
        "io.github.bytejuno.theta.plugin.hapi" -> R.drawable.ic_theta_hapi
        "io.github.bytejuno.theta.plugin.magpie" -> R.drawable.ic_theta_magpie
        "io.github.bytejuno.theta.plugin.pcbridge" -> R.drawable.ic_theta_pcbridge
        "io.github.bytejuno.themes.official" -> R.drawable.ic_theta_themes
        else -> when (type) {
            MarketPluginType.CODE -> R.drawable.ic_theta_code
            MarketPluginType.DATA -> R.drawable.ic_theta_data
            MarketPluginType.SCRIPT -> R.drawable.ic_theta_script
            MarketPluginType.HOOK -> R.drawable.ic_theta_hook
        }
    }
}
