package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.market.MarketConfirmation
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSheetHeader
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton

/** The host owns confirmation. Only the package information scrolls, never the actions. */
@Composable
internal fun PluginInstallSheet(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    ThetaBottomSheet(onDismissRequest = onDismiss, skipPartiallyExpanded = true) {
        ThetaSheetHeader(title, onDismiss)
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false)
                .verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
        SettingsCardDivider(insetStart = 0.dp)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ThetaTextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.cancel))
            }
            ThetaPrimaryButton(onClick = onConfirm, enabled = confirmEnabled, modifier = Modifier.weight(1.5f)) {
                Text(confirmLabel)
            }
        }
    }
}

@Composable
internal fun InstallIdentity(
    id: String, type: MarketPluginType, name: String, version: String? = null, preview: String? = null,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PluginIcon(PluginIconSpec(id, type, preview = preview))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (version != null) Text(version, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun InstallFact(label: Int, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(2f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun installSourceLabel(confirmation: MarketConfirmation?): String = stringResource(when {
    confirmation == null -> R.string.plugin_install_source_local_short
    confirmation.officialSource -> R.string.plugin_install_source_official_market
    else -> R.string.plugin_install_source_custom_market
})
