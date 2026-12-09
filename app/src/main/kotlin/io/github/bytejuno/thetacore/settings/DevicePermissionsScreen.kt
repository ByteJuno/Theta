package io.github.bytejuno.thetacore.settings

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.overlay.openFloatingPermissionSettings
import io.github.bytejuno.thetacore.plugin.openAccessibilitySettings
import io.github.bytejuno.thetacore.root.RootPermissionCheck
import io.github.bytejuno.thetacore.root.RootPermissionState
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.launch

internal enum class DeviceControlReadiness { ROOT, ACCESSIBILITY, NOT_READY }

/** Same passive inputs as ScreenRuntime; overlay permission is not a control backend. */
internal data class DevicePermissionsStatus(val root: Boolean, val accessibility: Boolean, val overlay: Boolean?) {
    val control get() = when {
        root -> DeviceControlReadiness.ROOT
        accessibility -> DeviceControlReadiness.ACCESSIBILITY
        else -> DeviceControlReadiness.NOT_READY
    }
}

@Composable
internal fun DevicePermissionsScreen(back: () -> Unit,
    checkPermission: suspend (Context) -> RootPermissionCheck? = { RootRuntime.checkPermission(it) },
) {
    val context = LocalContext.current
    val root by RootRuntime.readiness.collectAsState()
    val accessibility by ThetaAccessibilityService.readiness.collectAsState()
    val checkState by RootRuntime.permissionCheck.collectAsState()
    var overlay by remember { mutableStateOf<Boolean?>(null) }
    var settingsFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        overlay = runCatching { Settings.canDrawOverlays(context) }.getOrNull()
    }
    DevicePermissionsContent(DevicePermissionsStatus(root, accessibility, overlay), checkState, settingsFailed,
        back = back, checkRoot = {
            scope.launch { checkPermission(context) }
        }, openAccessibility = { settingsFailed = !openAccessibilitySettings(context) },
        openOverlay = { settingsFailed = !openFloatingPermissionSettings(context) },
        accessibilityContent = { AccessibilityEnhancementControls() },
        notificationContent = { io.github.bytejuno.thetacore.notification.NotificationPermissionCard() },
        virtualDisplayContent = { io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayControls() })
}

@Composable
internal fun DevicePermissionsContent(status: DevicePermissionsStatus, checkState: RootPermissionState,
    settingsFailed: Boolean, back: () -> Unit, checkRoot: () -> Unit,
    openAccessibility: () -> Unit, openOverlay: () -> Unit,
    notificationContent: @Composable () -> Unit = {},
    accessibilityContent: @Composable () -> Unit = {},
    virtualDisplayContent: @Composable () -> Unit = {},
) {
    val strings = uiStrings()
    SettingsPage(strings.get(R.string.device_permissions_title), back) {
        val controlReady = status.control != DeviceControlReadiness.NOT_READY
        val activeChannelName = strings.get(when (status.control) {
            DeviceControlReadiness.ROOT -> R.string.device_diag_channel_root
            DeviceControlReadiness.ACCESSIBILITY -> R.string.device_diag_channel_a11y
            DeviceControlReadiness.NOT_READY -> R.string.device_diag_channel_none
        })
        PermissionCard(R.string.device_control_title,
            if (controlReady) R.string.system_settings_ready else R.string.system_settings_not_ready,
            controlReady) {
            Text(
                strings.get(R.string.device_diag_channel_label, activeChannelName),
                style = MaterialTheme.typography.titleSmall,
                color = if (controlReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                strings.get(if (controlReady) R.string.device_diag_action_ok else R.string.device_diag_action_needed),
                style = MaterialTheme.typography.bodySmall,
                color = if (controlReady) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
            if (controlReady) Text(strings.get(status.control.label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(strings.get(R.string.device_permissions_advisory), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        PermissionCard(R.string.device_root_title,
            if (status.root) R.string.system_settings_ready else R.string.system_settings_not_ready, status.root) {
            Text(strings.get(R.string.device_root_explicit), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val rootActionLabel = strings.get(when {
                checkState.checking -> R.string.device_root_checking
                checkState.cleanupPending -> R.string.device_root_cleanup_waiting
                else -> R.string.device_root_check
            })
            if (status.root) {
                ThetaSecondaryButton(onClick = checkRoot, enabled = !checkState.inFlight) { Text(rootActionLabel) }
            } else {
                ThetaPrimaryButton(onClick = checkRoot, enabled = !checkState.inFlight) { Text(rootActionLabel) }
            }
            if (checkState.checking) ThetaLinearProgress(Modifier.fillMaxWidth())
            checkState.result?.takeUnless { it == RootPermissionCheck.CONFIRMED }?.let {
                Text(strings.get(when (it) {
                    RootPermissionCheck.CONFIRMED -> R.string.device_root_success
                    RootPermissionCheck.DENIED -> R.string.device_root_denied
                    RootPermissionCheck.UNAVAILABLE -> R.string.device_root_unavailable
                    RootPermissionCheck.FAILED -> R.string.device_root_failed
                    RootPermissionCheck.TIMED_OUT -> R.string.device_root_timeout
                    RootPermissionCheck.CANCELLED -> R.string.device_root_cancelled
                }), style = MaterialTheme.typography.bodySmall, color = if (it == RootPermissionCheck.CONFIRMED) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            }
            if (checkState.cleanupPending) {
                Text(strings.get(R.string.device_root_cleanup_blocked), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Text(strings.get(R.string.device_root_cleanup_recovery), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (checkState.result in setOf(RootPermissionCheck.TIMED_OUT, RootPermissionCheck.CANCELLED)) {
                Text(strings.get(R.string.device_root_cleanup_complete), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        PermissionCard(R.string.device_accessibility_title,
            if (status.accessibility) R.string.system_settings_ready else R.string.system_settings_not_ready, status.accessibility) {
            SystemSettingsButton(strings.get(R.string.device_accessibility_open), openAccessibility)
            accessibilityContent()
        }
        PermissionCard(R.string.device_overlay_title, when (status.overlay) {
            true -> R.string.system_settings_granted
            false -> R.string.system_settings_not_granted
            null -> R.string.settings_status_unknown
        }, status.overlay == true) {
            Text(strings.get(when (status.overlay) {
                true -> R.string.device_overlay_granted
                false -> R.string.device_overlay_denied
                null -> R.string.device_overlay_unknown
            }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SystemSettingsButton(strings.get(R.string.device_overlay_open), openOverlay)
        }
        virtualDisplayContent()
        notificationContent()
        if (settingsFailed) Text(strings.get(R.string.device_settings_failed), color = MaterialTheme.colorScheme.error)
    }
}

internal val DeviceControlReadiness.label: Int get() = when (this) {
    DeviceControlReadiness.ROOT -> R.string.device_control_root
    DeviceControlReadiness.ACCESSIBILITY -> R.string.device_control_accessibility
    DeviceControlReadiness.NOT_READY -> R.string.device_control_not_ready
}

@Composable
internal fun PermissionCard(title: Int, state: Int, ready: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PermissionStatusHeading(uiStrings().get(title), uiStrings().get(state), ready)
            content()
        }
    }
}
