package io.github.bytejuno.thetacore

import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import android.Manifest
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SystemSettingsButton
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton

@Composable
internal fun BackgroundDiagnostics() {
    val context = LocalContext.current
    var exempt by remember(context) { mutableStateOf<Boolean?>(null) }
    var settingsUnavailable by remember { mutableStateOf(false) }
    var notificationsGranted by remember(context) { mutableStateOf(true) }
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsGranted = it
    }
    LifecycleResumeEffect(context) {
        notificationsGranted = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        exempt = try {
            context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: SecurityException) {
            null
        }
        onPauseOrDispose {}
    }
    BackgroundDiagnosticsContent(exempt, settingsUnavailable, notificationsGranted,
        { settingsUnavailable = !context.openBackgroundSettings() },
        { requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) })
}

@Composable
internal fun BackgroundDiagnosticsContent(exempt: Boolean?, settingsUnavailable: Boolean, notificationsGranted: Boolean,
    openSettings: () -> Unit, requestNotifications: () -> Unit,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(tokens.contentGap)) {
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsStatusBadge(
                    strings.get(when (exempt) {
                        true -> R.string.system_settings_background_exempt
                        false -> R.string.system_settings_background_restricted
                        null -> R.string.background_unknown
                    }),
                    positive = exempt == true,
                )
                if (exempt == true) {
                    Text(
                        strings.get(R.string.background_oem_caveat),
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                SystemSettingsButton(strings.get(R.string.background_open_settings), openSettings)
                if (settingsUnavailable) {
                    Text(
                        strings.get(R.string.background_manual_path),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                    )
                }
                val description = strings.get(if (expanded) R.string.system_settings_expanded else R.string.system_settings_collapsed)
                ThetaTextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)
                    .semantics { stateDescription = description }) {
                    Text(strings.get(R.string.system_settings_background_help), Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    ThetaExpandChevron(expanded, Modifier.size(18.dp))
                }
                ThetaExpandable(expanded) {
                    Text(
                        strings.get(R.string.background_vendor_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (!notificationsGranted) {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsStatusBadge(strings.get(R.string.chat_notifications_denied), positive = false)
                    ThetaSecondaryButton(onClick = requestNotifications) {
                        Text(strings.get(R.string.background_enable_notifications))
                    }
                }
            }
        }
    }
}
