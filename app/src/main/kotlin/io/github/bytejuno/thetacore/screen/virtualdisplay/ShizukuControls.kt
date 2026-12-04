package io.github.bytejuno.thetacore.screen.virtualdisplay

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ShizukuControls(status: ShizukuStatus, channel: VirtualDisplayChannel, saving: Boolean,
    request: () -> Unit, select: (VirtualDisplayChannel) -> Unit) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(strings.get(R.string.virtual_shizuku_title), style = MaterialTheme.typography.titleMedium)
            Text(strings.get(when {
                status.ready -> R.string.virtual_shizuku_ready
                !status.installed -> R.string.virtual_shizuku_missing
                !status.running -> R.string.virtual_shizuku_stopped
                else -> R.string.virtual_shizuku_unauthorized
            }))
            Text(strings.get(R.string.virtual_shizuku_help), style = MaterialTheme.typography.bodySmall)
            ThetaPrimaryButton(onClick = request, enabled = status.installed && status.running && !status.ready && !status.requesting) {
                Text(strings.get(if (status.requesting) R.string.virtual_shizuku_waiting else R.string.virtual_shizuku_connect))
            }
            if (status.failed) Text(strings.get(R.string.virtual_shizuku_failed), color = MaterialTheme.colorScheme.error)
            Text(strings.get(R.string.virtual_channel_title), style = MaterialTheme.typography.titleSmall)
            VirtualDisplayChannel.entries.forEach { value ->
                val selected = channel == value
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected,
                    enabled = !saving, role = Role.RadioButton, onClick = { select(value) }),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!tokens.hyper) ThetaChoiceIndicator(selected = selected, enabled = !saving)
                    Text(
                        strings.get(when (value) {
                            VirtualDisplayChannel.AUTO -> R.string.virtual_channel_auto
                            VirtualDisplayChannel.ROOT -> R.string.virtual_channel_root
                            VirtualDisplayChannel.SHIZUKU -> R.string.virtual_channel_shizuku
                        }),
                        Modifier.weight(1f),
                        color = if (tokens.hyper && selected) colors.primary else colors.onSurface,
                    )
                    if (tokens.hyper) ThetaChoiceIndicator(selected = selected, enabled = !saving)
                }
            }
        }
    }
}
