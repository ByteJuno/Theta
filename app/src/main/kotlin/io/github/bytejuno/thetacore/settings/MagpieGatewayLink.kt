package io.github.bytejuno.thetacore.settings

import androidx.compose.runtime.Composable
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.sdk.SettingsPage as PluginSettingsPage
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.plugin.MAGPIE_ID
import io.github.bytejuno.thetacore.plugin.magpieSettingsPage

@Composable
internal fun MagpieGatewayLink(
    host: ThetaApplication,
    manage: (() -> Unit)?,
    open: ((PluginSettingsPage) -> Unit)?,
) {
    val strings = uiStrings()
    val plugin = host.plugins.plugins.firstOrNull { it.manifest.id == MAGPIE_ID }
    val policy = host.crashRecovery.policy
    val page = magpieSettingsPage(plugin?.manifest?.id,
        open != null && !policy.skipCode && !policy.skipData && plugin != null &&
            plugin.enabled && !plugin.busy && !plugin.pendingDelete) { plugin?.pages.orEmpty() }
    if (page == null && manage == null) return
    val summary = when {
        page != null -> R.string.magpie_open
        plugin != null -> R.string.magpie_manage
        else -> R.string.magpie_discover
    }
    SettingsItemGroup(1) {
        SettingsLink(strings.get(R.string.magpie_title), strings.get(summary), icon = R.drawable.ic_theta_magpie) {
            if (page != null && open != null) open(page) else manage?.invoke()
        }
    }
}
