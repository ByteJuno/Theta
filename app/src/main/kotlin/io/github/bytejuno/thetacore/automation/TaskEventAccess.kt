package io.github.bytejuno.thetacore.automation

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.notification.NotificationRuntime
import io.github.bytejuno.thetacore.notification.ThetaNotificationListenerService
import io.github.bytejuno.thetacore.notification.openNotificationAccessSettings
import io.github.bytejuno.thetacore.plugin.openAccessibilitySettings
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.openAppDetailsSettings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.uiStrings

internal enum class NotificationTriggerAccess {
    READY,
    NEEDS_SYSTEM,
    NEEDS_APP_TOGGLE,
    UNKNOWN,
}

internal fun checkNotificationTriggerAccess(context: Context): NotificationTriggerAccess = runCatching {
    val manager = context.getSystemService(NotificationManager::class.java)
        ?: return@runCatching NotificationTriggerAccess.UNKNOWN
    val granted = manager.isNotificationListenerAccessGranted(
        ComponentName(context, ThetaNotificationListenerService::class.java),
    )
    if (!granted) NotificationTriggerAccess.NEEDS_SYSTEM
    else if (NotificationRuntime.history(context).refresh().readable) NotificationTriggerAccess.READY
    else NotificationTriggerAccess.NEEDS_APP_TOGGLE
}.getOrDefault(NotificationTriggerAccess.UNKNOWN)

internal fun hasBluetoothConnectAccess(context: Context): Boolean = runCatching {
    context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
}.getOrDefault(false)

@Composable
internal fun TaskEventPermissionCard(kind: EventTriggerKind) {
    if (kind != EventTriggerKind.NOTIFICATION && kind != EventTriggerKind.FOREGROUND_APP && kind != EventTriggerKind.BLUETOOTH) {
        return
    }
    val strings = uiStrings()
    var failed by remember { mutableStateOf(false) }
    SettingsCard {
        when (kind) {
            EventTriggerKind.NOTIFICATION -> NotificationTriggerLink { failed = true }
            EventTriggerKind.FOREGROUND_APP -> AccessibilityTriggerLink { failed = true }
            EventTriggerKind.BLUETOOTH -> BluetoothTriggerLink { failed = true }
            else -> Unit
        }
    }
    if (failed) Text(strings.get(R.string.device_settings_failed), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun TaskEventHealthCard(tasks: List<ScheduledTask>, onSettingsFailed: () -> Unit) {
    val hasBluetooth = tasks.any { it.trigger?.kind == EventTriggerKind.BLUETOOTH }
    SettingsCard {
        NotificationTriggerLink(onSettingsFailed)
        SettingsCardDivider()
        AccessibilityTriggerLink(onSettingsFailed)
        if (hasBluetooth) {
            SettingsCardDivider()
            BluetoothTriggerLink(onSettingsFailed)
        }
    }
}

@Composable
private fun NotificationTriggerLink(onSettingsFailed: () -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val active = LocalThetaPageActive.current
    var state by remember(context) { mutableStateOf(NotificationTriggerAccess.UNKNOWN) }
    fun refresh() { state = checkNotificationTriggerAccess(context) }
    LifecycleResumeEffect(active, context) {
        if (active) refresh()
        onPauseOrDispose { }
    }
    SettingsLink(
        strings.get(R.string.task_event_perm_notification_title),
        strings.get(when (state) {
            NotificationTriggerAccess.READY -> R.string.task_event_perm_notification_ready
            NotificationTriggerAccess.NEEDS_SYSTEM -> R.string.task_event_perm_notification_system
            NotificationTriggerAccess.NEEDS_APP_TOGGLE -> R.string.task_event_perm_notification_app
            NotificationTriggerAccess.UNKNOWN -> R.string.device_access_unknown
        }),
    ) {
        if (state == NotificationTriggerAccess.NEEDS_APP_TOGGLE) {
            runCatching { NotificationRuntime.history(context).setEnabled(true) }
            refresh()
        } else if (!openNotificationAccessSettings(context)) {
            onSettingsFailed()
        }
    }
}

@Composable
private fun AccessibilityTriggerLink(onSettingsFailed: () -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val ready by ThetaAccessibilityService.readiness.collectAsState()
    SettingsLink(
        strings.get(R.string.task_event_perm_accessibility_title),
        strings.get(if (ready) R.string.task_event_perm_accessibility_ready else R.string.task_event_perm_accessibility_off),
    ) {
        if (!openAccessibilitySettings(context)) onSettingsFailed()
    }
}

@Composable
private fun BluetoothTriggerLink(onSettingsFailed: () -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val active = LocalThetaPageActive.current
    var granted by remember(context) { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(false) }
    fun refresh() { granted = hasBluetoothConnectAccess(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    LifecycleResumeEffect(active, context) {
        if (active) refresh()
        onPauseOrDispose { }
    }
    SettingsLink(
        strings.get(R.string.task_event_perm_bluetooth_title),
        strings.get(if (granted) R.string.task_event_perm_bluetooth_ready else R.string.task_event_perm_bluetooth_off),
    ) {
        if (!granted && !requested) {
            requested = true
            launcher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else if (!openAppDetailsSettings(context)) {
            onSettingsFailed()
        }
    }
}
