package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun SystemSettingsButton(label: String, onClick: () -> Unit) {
    ThetaSecondaryButton(onClick = onClick) {
        Text(label, Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(8.dp))
        Icon(painterResource(R.drawable.ic_settings_open_external),
            uiStrings().get(R.string.system_settings_external), Modifier.size(18.dp))
    }
}

/** Let long titles wrap without moving the status to a different horizontal anchor. */
@Composable
internal fun PermissionStatusHeading(title: String, state: String, ready: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Box(Modifier.widthIn(max = 120.dp)) { SettingsStatusBadge(state, ready) }
    }
}
