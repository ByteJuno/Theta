package io.github.bytejuno.thetacore.settings

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.overlay.openFloatingPermissionSettings
import io.github.bytejuno.thetacore.plugin.openAccessibilitySettings
import io.github.bytejuno.thetacore.root.RootPermissionCheck
import io.github.bytejuno.thetacore.root.RootPermissionState
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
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
        openOverlay = { settingsFailed = !openFloatingPermissionSettings(context) })
}

@Composable
internal fun DevicePermissionsContent(status: DevicePermissionsStatus, checkState: RootPermissionState,
    settingsFailed: Boolean, back: () -> Unit, checkRoot: () -> Unit,
    openAccessibility: () -> Unit, openOverlay: () -> Unit,
) {
    val strings = uiStrings()
    SettingsPage(strings.get(R.string.device_permissions_title), back) {
        Text(strings.get(R.string.device_control_title), style = MaterialTheme.typography.titleMedium)
        Text(strings.get(when (status.control) {
            DeviceControlReadiness.ROOT -> R.string.device_control_root
            DeviceControlReadiness.ACCESSIBILITY -> R.string.device_control_accessibility
            DeviceControlReadiness.NOT_READY -> R.string.device_control_not_ready
        }))
        Text(strings.get(R.string.device_permissions_advisory), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider()
        Text(strings.get(R.string.device_root_title), style = MaterialTheme.typography.titleMedium)
        Text(strings.get(if (status.root) R.string.device_root_confirmed else R.string.device_root_unconfirmed))
        Text(strings.get(R.string.device_root_explicit), style = MaterialTheme.typography.bodySmall)
        Button(onClick = checkRoot, enabled = !checkState.inFlight) {
            Text(strings.get(when {
                checkState.checking -> R.string.device_root_checking
                checkState.cleanupPending -> R.string.device_root_cleanup_waiting
                else -> R.string.device_root_check
            }))
        }
        if (checkState.checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        checkState.result?.let {
            Text(strings.get(when (it) {
                RootPermissionCheck.CONFIRMED -> R.string.device_root_success
                RootPermissionCheck.DENIED -> R.string.device_root_denied
                RootPermissionCheck.UNAVAILABLE -> R.string.device_root_unavailable
                RootPermissionCheck.FAILED -> R.string.device_root_failed
                RootPermissionCheck.TIMED_OUT -> R.string.device_root_timeout
                RootPermissionCheck.CANCELLED -> R.string.device_root_cancelled
            }), color = if (it == RootPermissionCheck.CONFIRMED) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
        }
        if (checkState.cleanupPending) {
            Text(strings.get(R.string.device_root_cleanup_blocked), color = MaterialTheme.colorScheme.error)
            Text(strings.get(R.string.device_root_cleanup_recovery), style = MaterialTheme.typography.bodySmall)
        } else if (checkState.result in setOf(RootPermissionCheck.TIMED_OUT, RootPermissionCheck.CANCELLED)) {
            Text(strings.get(R.string.device_root_cleanup_complete))
        }
        HorizontalDivider()
        Text(strings.get(R.string.device_accessibility_title), style = MaterialTheme.typography.titleMedium)
        Text(strings.get(if (status.accessibility) R.string.device_accessibility_ready else R.string.device_accessibility_not_ready))
        OutlinedButton(onClick = openAccessibility) { Text(strings.get(R.string.device_accessibility_open)) }
        HorizontalDivider()
        Text(strings.get(R.string.device_overlay_title), style = MaterialTheme.typography.titleMedium)
        Text(strings.get(when (status.overlay) {
            true -> R.string.device_overlay_granted
            false -> R.string.device_overlay_denied
            null -> R.string.device_overlay_unknown
        }))
        OutlinedButton(onClick = openOverlay) { Text(strings.get(R.string.device_overlay_open)) }
        if (settingsFailed) Text(strings.get(R.string.device_settings_failed), color = MaterialTheme.colorScheme.error)
    }
}
