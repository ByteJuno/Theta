package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.PluginImportSession
import io.github.bytejuno.thetacore.plugin.market.StagedScriptPlugin
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog

@Composable
internal fun MarketScriptConfirmation(staged: StagedScriptPlugin, session: PluginImportSession,
    dismiss: () -> Unit, install: (Boolean) -> Unit) {
    var detailsExpanded by remember(staged, session) { mutableStateOf(false) }
    val confirmation = checkNotNull(session.marketConfirmation)
    val normalizedVersion = staged.manifest.version.trimStart { it == 'v' || it == 'V' }
    ThetaDialog(
        title = stringResource(R.string.market_script_confirm_title, confirmation.entry.name),
        onDismissRequest = dismiss,
        confirmLabel = stringResource(R.string.install),
        onConfirm = { install(true) },
        confirmEnabled = true,
        dismissLabel = stringResource(R.string.cancel),
        onDismiss = dismiss,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.plugin_install_version_short, normalizedVersion),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        stringResource(R.string.market_script_confirm_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            InstallTechnicalDetailsSection(
                label = stringResource(R.string.plugin_install_technical_details),
                expanded = detailsExpanded,
                onToggle = { detailsExpanded = !detailsExpanded },
            ) {
                Text(
                    stringResource(
                        R.string.market_script_confirm_metadata,
                        staged.manifest.id,
                        staged.manifest.version,
                        staged.manifest.versionCode,
                        confirmation.version.repositoryUrl,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            MarketAuthorityNotice(session)
        }
    }
}
