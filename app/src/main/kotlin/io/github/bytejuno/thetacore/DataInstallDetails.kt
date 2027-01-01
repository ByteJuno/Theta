package io.github.bytejuno.thetacore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.plugin.StagedPluginData
import io.github.bytejuno.thetacore.plugin.market.MarketConfirmation
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.ui.plugins.InstallFact
import io.github.bytejuno.thetacore.ui.plugins.InstallIdentity
import io.github.bytejuno.thetacore.ui.plugins.InstallTechnicalDetailsSection
import io.github.bytejuno.thetacore.ui.plugins.installSourceLabel

@Composable
internal fun DataInstallDetails(
    plugin: StagedPluginData,
    acknowledged: Boolean = true,
    confirmation: MarketConfirmation? = null,
    extraDetails: @Composable () -> Unit = {},
    onAcknowledged: (Boolean) -> Unit = {},
) {
    var detailsExpanded by remember(plugin.sha256) { mutableStateOf(false) }
    val normalizedVersion = plugin.manifest.version.trimStart { it == 'v' || it == 'V' }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        InstallIdentity(plugin.manifest.id, MarketPluginType.DATA, plugin.manifest.name,
            stringResource(R.string.plugin_install_version_short, normalizedVersion))
        InstallFact(R.string.plugin_page_source, installSourceLabel(confirmation))
        // Keep security/identity notices rendered directly via stringResource so locale packs cannot override them.
        Text(
            stringResource(R.string.author_unverified),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Show the exact digest and every destination before asking for confirmation.
        Text(stringResource(R.string.digest_notice), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.package_digest, plugin.sha256), style = MaterialTheme.typography.bodySmall)
        if (plugin.destinations.isNotEmpty()) {
            Text(stringResource(R.string.destinations_title), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            plugin.destinations.forEach { destination ->
                Text(
                    stringResource(R.string.destination_metadata, destination.path, destination.url, destination.host),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Text(
            stringResource(R.string.data_acknowledgement),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        InstallTechnicalDetailsSection(
            label = stringResource(R.string.plugin_install_technical_details),
            expanded = detailsExpanded,
            onToggle = { detailsExpanded = !detailsExpanded },
        ) {
            Text(
                stringResource(
                    R.string.package_metadata,
                    plugin.manifest.name,
                    plugin.manifest.id,
                    plugin.manifest.version,
                    plugin.manifest.versionCode,
                    plugin.manifest.apiLevel,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(
                    R.string.package_capabilities,
                    plugin.manifest.provides.takeIf { it.isNotEmpty() }?.joinToString() ?: stringResource(R.string.none),
                    plugin.manifest.declares.takeIf { it.isNotEmpty() }?.joinToString() ?: stringResource(R.string.none),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(stringResource(R.string.plugin_env_none_required), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.data_capability_notice), style = MaterialTheme.typography.bodySmall)
        }
        extraDetails()
    }
}
