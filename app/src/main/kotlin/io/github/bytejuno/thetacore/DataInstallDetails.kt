package io.github.bytejuno.thetacore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.plugins.InstallTechnicalDetailsSection

@Composable
internal fun DataInstallDetails(
    plugin: StagedPluginData,
    acknowledged: Boolean = true,
    extraDetails: @Composable () -> Unit = {},
    onAcknowledged: (Boolean) -> Unit = {},
) {
    var detailsExpanded by remember(plugin.sha256) { mutableStateOf(false) }
    val normalizedVersion = plugin.manifest.version.trimStart { it == 'v' || it == 'V' }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SettingsCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(plugin.manifest.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    stringResource(R.string.plugin_install_version_short, normalizedVersion),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Keep security/identity notices rendered directly via stringResource so locale packs cannot override them.
        Text(
            stringResource(R.string.author_unverified),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
            Text(stringResource(R.string.data_capability_notice), style = MaterialTheme.typography.bodySmall)
        }
        extraDetails()
    }
}
