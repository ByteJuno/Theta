package io.github.bytejuno.thetacore.notification

import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.bytejuno.thetacore.R
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.PermissionStatusHeading
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.settings.SystemSettingsButton
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun NotificationPermissionCard() {
    val context = LocalContext.current
    val history = remember(context) { NotificationRuntime.history(context) }
    val state by history.state.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { history.refresh() }
    NotificationPermissionContent(state, busy, feedback,
        openSettings = { feedback = if (openNotificationAccessSettings(context)) null else R.string.device_settings_failed },
        setEnabled = { enabled ->
            busy = true
            feedback = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { history.setEnabled(enabled) }
                } catch (_: IOException) { if (enabled) feedback = R.string.notification_save_failed
                } catch (_: SecurityException) { if (enabled) feedback = R.string.notification_save_failed
                } finally { busy = false }
            }
        }, clear = { history.clearHistory(); feedback = R.string.notification_cleared })
}

@Composable
internal fun NotificationPermissionContent(state: NotificationAccessState, busy: Boolean, feedback: Int?,
    openSettings: () -> Unit, setEnabled: (Boolean) -> Unit, clear: () -> Unit,
) {
    val strings = uiStrings()
    val toggleAvailable = !busy && !state.disablePending
    val tokens = LocalThetaThemeTokens.current
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PermissionStatusHeading(strings.get(R.string.notification_access_title),
                strings.get(if (state.granted) R.string.notification_access_ready else R.string.notification_access_off), state.granted)
            Text(strings.get(R.string.notification_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!state.disablePending) {
                SystemSettingsButton(strings.get(R.string.notification_open_settings), openSettings)
            }
        }
        SettingsCardDivider(insetStart = 0.dp)
        SettingsSwitchRow(strings.get(R.string.notification_history_toggle), state.enabled,
            onCheckedChange = setEnabled, enabled = toggleAvailable)
        SettingsCardDivider(insetStart = 0.dp)
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.disablePending) {
                Text(strings.get(R.string.notification_disable_pending), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                ThetaPrimaryButton(onClick = { setEnabled(false) }, enabled = !busy) {
                    Text(strings.get(R.string.notification_retry_disable))
                }
                SystemSettingsButton(strings.get(R.string.notification_revoke_access), openSettings)
            } else {
                Text(strings.get(if (state.readable) R.string.notification_reading_enabled else R.string.notification_reading_disabled),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
            ThetaSecondaryButton(onClick = clear, enabled = state.count > 0 && !busy) {
                Text(strings.get(R.string.notification_clear))
            }
            feedback?.let {
                Text(strings.get(it), style = MaterialTheme.typography.bodySmall, color = if (it == R.string.notification_cleared) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error)
            }
        }
    }
}
