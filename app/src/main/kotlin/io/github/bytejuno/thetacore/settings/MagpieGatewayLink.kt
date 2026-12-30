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
    discover: (() -> Unit)?,
) {
    val strings = uiStrings()
    val plugin = host.plugins.plugins.firstOrNull { it.manifest.id == MAGPIE_ID }
    val policy = host.crashRecovery.policy
    val page = magpieSettingsPage(plugin?.manifest?.id,
        open != null && !policy.skipCode && !policy.skipData && plugin != null &&
            plugin.enabled && !plugin.busy && !plugin.pendingDelete) { plugin?.pages.orEmpty() }
    val action = magpieGatewayAction(page, plugin != null, policy.skipCode || policy.skipData, manage, open, discover)
        ?: return
    SettingsItemGroup(1) {
        SettingsLink(strings.get(R.string.magpie_title), strings.get(action.description),
            icon = R.drawable.ic_theta_magpie, onClick = action.run)
    }
}

internal class MagpieGatewayAction(val description: Int, val run: () -> Unit)

internal fun magpieGatewayAction(
    page: PluginSettingsPage?, installed: Boolean, recovering: Boolean,
    manage: (() -> Unit)?, open: ((PluginSettingsPage) -> Unit)?, discover: (() -> Unit)?,
): MagpieGatewayAction? = when {
    !recovering && installed && page != null && open != null -> MagpieGatewayAction(R.string.magpie_open) { open(page) }
    !recovering && !installed && discover != null -> MagpieGatewayAction(R.string.magpie_find, discover)
    manage != null -> MagpieGatewayAction(
        if (installed || recovering) R.string.magpie_manage else R.string.magpie_discover, manage)
    else -> null
}
