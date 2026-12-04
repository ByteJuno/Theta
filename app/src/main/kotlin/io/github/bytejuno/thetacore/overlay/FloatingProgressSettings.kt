package io.github.bytejuno.thetacore.overlay

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.settings.PermissionStatusHeading
import io.github.bytejuno.thetacore.settings.SystemSettingsButton
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun FloatingProgressSettings(host: ThetaApplication, back: () -> Unit) {
    val runtime = host.floatingProgress
    val enabled by runtime.enabled.collectAsState()
    val permission by runtime.permission.collectAsState()
    var failed by remember { mutableStateOf(false) }
    FloatingProgressSettingsContent(enabled, permission, failed, runtime::setEnabled,
        { failed = !openFloatingPermissionSettings(host) }, back)
}

@Composable
internal fun FloatingProgressSettingsContent(enabled: Boolean, permission: Boolean, failed: Boolean,
    setEnabled: (Boolean) -> Unit, openPermission: () -> Unit, back: () -> Unit,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val title = strings.get(R.string.floating_progress_title)
    SettingsPage(title, back) {
        SettingsCard {
            SettingsSwitchRow(
                title = strings.get(R.string.system_settings_overlay_feature), checked = enabled,
                onCheckedChange = setEnabled,
                subtitle = strings.get(if (enabled) R.string.system_settings_on else R.string.system_settings_off),
            )
        }
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PermissionStatusHeading(strings.get(R.string.system_settings_overlay_permission),
                    strings.get(if (permission) R.string.system_settings_granted else R.string.system_settings_not_granted), permission)
                Text(
                    strings.get(if (permission) R.string.floating_progress_granted else R.string.floating_progress_fallback),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (enabled && !permission) {
                    SystemSettingsButton(strings.get(R.string.floating_progress_grant), openPermission)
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
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(strings.get(R.string.floating_guide_title), style = MaterialTheme.typography.titleSmall)
                Surface(
                    shape = CircleShape,
                    color = colors.surfaceContainerHigh,
                    contentColor = colors.onSurface,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(strings.get(R.string.chat_running), style = MaterialTheme.typography.labelLarge)
                        Surface(
                            shape = CircleShape,
                            color = colors.errorContainer,
                            contentColor = colors.onErrorContainer,
                        ) {
                            Text(
                                strings.get(R.string.chat_stop),
                                Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        R.string.floating_guide_tap to R.string.floating_guide_tap_desc,
                        R.string.floating_guide_drag to R.string.floating_guide_drag_desc,
                        R.string.floating_guide_stop to R.string.floating_guide_stop_desc,
                    ).forEach { (actionLabel, resultLabel) ->
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = tokens.cardShape,
                            color = colors.surfaceContainerLow,
                        ) {
                            Column(
                                Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(strings.get(actionLabel), style = MaterialTheme.typography.labelMedium, color = colors.primary)
                                Text(strings.get(resultLabel), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        for ((heading, detail) in listOf(
            R.string.system_settings_overlay_when to R.string.system_settings_overlay_when_detail,
            R.string.system_settings_overlay_return to R.string.system_settings_overlay_return_detail,
            R.string.system_settings_overlay_stop to R.string.system_settings_overlay_stop_detail,
        )) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(strings.get(heading), Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.titleSmall)
                SettingsHintText(strings.get(detail))
            }
        }
    }
}
