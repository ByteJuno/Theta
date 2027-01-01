package io.github.bytejuno.thetacore.screen.virtualdisplay

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.PermissionStatusHeading
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsRadioGroup
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ShizukuControls(status: ShizukuStatus, channel: VirtualDisplayChannel, saving: Boolean,
    request: () -> Unit, select: (VirtualDisplayChannel) -> Unit) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PermissionStatusHeading(strings.get(R.string.virtual_shizuku_title), strings.get(when {
                status.ready -> R.string.virtual_shizuku_ready
                !status.installed -> R.string.virtual_shizuku_missing
                !status.running -> R.string.virtual_shizuku_stopped
                else -> R.string.virtual_shizuku_unauthorized
            }), status.ready)
            Text(strings.get(R.string.virtual_shizuku_help), style = MaterialTheme.typography.bodySmall)
            ThetaPrimaryButton(onClick = request, enabled = status.installed && status.running && !status.ready && !status.requesting) {
                Text(strings.get(if (status.requesting) R.string.virtual_shizuku_waiting else R.string.virtual_shizuku_connect))
            }
            if (status.failed) Text(strings.get(R.string.virtual_shizuku_failed), color = MaterialTheme.colorScheme.error)
            Text(strings.get(R.string.virtual_channel_title), style = MaterialTheme.typography.titleSmall)
        }
        SettingsRadioGroup {
            VirtualDisplayChannel.entries.forEach { value ->
                SettingsCardDivider(insetStart = 0.dp)
                SettingsRadioRow(
                    label = strings.get(when (value) {
                        VirtualDisplayChannel.AUTO -> R.string.virtual_channel_auto
                        VirtualDisplayChannel.ROOT -> R.string.virtual_channel_root
                        VirtualDisplayChannel.SHIZUKU -> R.string.virtual_channel_shizuku
                    }),
                    selected = channel == value,
                    enabled = !saving,
                    onClick = { select(value) },
                )
            }
        }
    }
}
