package io.github.bytejuno.thetacore

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.bytejuno.thetacore.plugin.StagedPluginData
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox

@Composable
internal fun DataInstallDetails(plugin: StagedPluginData, acknowledged: Boolean, extraDetails: @Composable () -> Unit = {}, onAcknowledged: (Boolean) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.package_metadata, plugin.manifest.name, plugin.manifest.id, plugin.manifest.version, plugin.manifest.versionCode, plugin.manifest.apiLevel))
        Text(stringResource(
            R.string.package_capabilities,
            plugin.manifest.provides.takeIf { it.isNotEmpty() }?.joinToString() ?: stringResource(R.string.none),
            plugin.manifest.declares.takeIf { it.isNotEmpty() }?.joinToString() ?: stringResource(R.string.none),
        ))
        Text(stringResource(R.string.plugin_env_none_required))
        Text(stringResource(R.string.author_unverified))
        Text(stringResource(R.string.digest_notice))
        Text(stringResource(R.string.package_digest, plugin.sha256))
        Text(stringResource(R.string.destinations_title))
        plugin.destinations.forEach { destination ->
            Text(stringResource(R.string.destination_metadata, destination.path, destination.url, destination.host))
        }
        Text(stringResource(R.string.data_capability_notice))
        extraDetails()
        Row(verticalAlignment = Alignment.CenterVertically) {
            ThetaCheckbox(checked = acknowledged, onCheckedChange = onAcknowledged)
            Text(stringResource(R.string.data_acknowledgement))
        }
    }
}
