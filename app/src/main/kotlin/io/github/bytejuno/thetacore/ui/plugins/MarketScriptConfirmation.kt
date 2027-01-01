package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.PluginImportSession
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.plugin.market.StagedScriptPlugin

@Composable
internal fun MarketScriptConfirmation(staged: StagedScriptPlugin, session: PluginImportSession,
    dismiss: () -> Unit, install: (Boolean) -> Unit) {
    var detailsExpanded by remember(staged, session) { mutableStateOf(false) }
    val confirmation = checkNotNull(session.marketConfirmation)
    val normalizedVersion = staged.manifest.version.trimStart { it == 'v' || it == 'V' }
    PluginInstallSheet(
        title = stringResource(R.string.import_smart_script_zip_title),
        confirmLabel = stringResource(R.string.install),
        onConfirm = { install(true) },
        onDismiss = dismiss,
    ) {
        InstallIdentity(staged.manifest.id, MarketPluginType.SCRIPT, confirmation.entry.name,
            stringResource(R.string.plugin_install_version_short, normalizedVersion))
        InstallFact(R.string.plugin_page_source, installSourceLabel(confirmation))
        InstallFact(R.string.plugin_page_tools, staged.manifest.tools.size.toString())
        Text(stringResource(R.string.market_script_confirm_notice), style = MaterialTheme.typography.bodyMedium)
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
