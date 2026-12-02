package io.github.bytejuno.thetacore.overlay

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun FloatingProgressSettings(host: ThetaApplication, back: () -> Unit) {
    val runtime = host.floatingProgress
    val enabled by runtime.enabled.collectAsState()
    val permission by runtime.permission.collectAsState()
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val title = strings.get(R.string.floating_progress_title)
    var failed by remember { mutableStateOf(false) }
    SettingsPage(title, back) {
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = tokens.pageInset, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                ThetaSwitch(
                    checked = enabled,
                    onCheckedChange = runtime::setEnabled,
                    modifier = Modifier.semantics { contentDescription = title },
                )
            }
            SettingsCardDivider()
            Text(
                strings.get(R.string.floating_progress_description),
                Modifier.fillMaxWidth().padding(tokens.pageInset),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(strings.get(R.string.device_overlay_title), style = MaterialTheme.typography.titleSmall)
                    SettingsStatusBadge(
                        strings.get(if (permission) R.string.settings_allowed else R.string.settings_off),
                        positive = permission,
                    )
                }
                Text(
                    strings.get(if (permission) R.string.floating_progress_granted else R.string.floating_progress_fallback),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (enabled && !permission) {
                    OutlinedButton(onClick = {
                        failed = !openFloatingPermissionSettings(host)
                    }) { Text(strings.get(R.string.floating_progress_grant)) }
                }
                if (failed) {
                    Text(
                        strings.get(R.string.floating_progress_settings_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                    )
                }
            }
        }
    }
}
