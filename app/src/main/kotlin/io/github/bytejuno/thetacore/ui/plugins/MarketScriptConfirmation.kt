package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.PluginImportSession
import io.github.bytejuno.thetacore.plugin.market.StagedScriptPlugin
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog

@Composable
internal fun MarketScriptConfirmation(staged: StagedScriptPlugin, session: PluginImportSession,
    dismiss: () -> Unit, install: (Boolean) -> Unit) {
    var authority by remember(staged) { mutableStateOf(false) }
    val confirmation = checkNotNull(session.marketConfirmation)
    ThetaDialog(
        title = stringResource(R.string.market_script_confirm_title, confirmation.entry.name),
        onDismissRequest = dismiss,
        confirmLabel = stringResource(R.string.install),
        onConfirm = { install(authority) },
        confirmEnabled = authority,
        dismissLabel = stringResource(R.string.cancel),
        onDismiss = dismiss,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.market_script_confirm_metadata, staged.manifest.id,
                staged.manifest.version, staged.manifest.versionCode, confirmation.version.repositoryUrl))
            Text(stringResource(R.string.market_script_confirm_notice))
            MarketAuthorityConsent(session, authority) { authority = it }
        }
    }
}
