package io.github.bytejuno.thetacore.notification

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.PermissionCard
import io.github.bytejuno.thetacore.settings.SystemSettingsButton
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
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
    PermissionCard(R.string.notification_access_title,
        if (state.granted) R.string.notification_access_ready else R.string.notification_access_off, state.granted) {
        Text(strings.get(R.string.notification_privacy), style = MaterialTheme.typography.bodySmall)
        if (!state.disablePending) {
            SystemSettingsButton(strings.get(R.string.notification_open_settings), openSettings)
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = state.enabled, enabled = toggleAvailable, role = Role.Switch, onValueChange = setEnabled),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(strings.get(R.string.notification_history_toggle), Modifier.weight(1f))
            ThetaSwitch(checked = state.enabled, onCheckedChange = null, enabled = toggleAvailable)
        }
        if (state.disablePending) {
            Text(strings.get(R.string.notification_disable_pending), color = MaterialTheme.colorScheme.error)
            ThetaPrimaryButton(onClick = { setEnabled(false) }, enabled = !busy) {
                Text(strings.get(R.string.notification_retry_disable))
            }
            SystemSettingsButton(strings.get(R.string.notification_revoke_access), openSettings)
        } else {
            Text(strings.get(if (state.readable) R.string.notification_reading_enabled else R.string.notification_reading_disabled),
                style = MaterialTheme.typography.bodySmall)
        }
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        ThetaSecondaryButton(onClick = clear, enabled = state.count > 0 && !busy) {
            Text(strings.get(R.string.notification_clear))
        }
        feedback?.let {
            Text(strings.get(it), color = if (it == R.string.notification_cleared) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.error)
        }
    }
}
