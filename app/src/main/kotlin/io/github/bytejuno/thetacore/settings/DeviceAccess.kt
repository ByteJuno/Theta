package io.github.bytejuno.thetacore.settings

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.entry.ThetaVoiceInteractionService
import io.github.bytejuno.thetacore.voice.openDefaultAssistantSettings

internal enum class DeviceAccess(val title: Int, val description: Int) {
    OVERLAY(R.string.device_overlay_open, R.string.device_access_overlay_hint),
    ASSISTANT(R.string.device_access_assistant, R.string.device_access_assistant_hint),
    MICROPHONE(R.string.device_access_microphone, R.string.device_access_microphone_hint),
    NOTIFICATIONS(R.string.device_access_notifications, R.string.device_access_notifications_hint),
    BATTERY(R.string.device_access_battery, R.string.device_access_battery_hint),
}

/** Read each switch separately. A missing system service must not mark the other switches as off. */
internal fun deviceAccessSnapshot(context: Context): Map<DeviceAccess, Boolean?> = DeviceAccess.entries.associateWith { item ->
    runCatching {
        when (item) {
            DeviceAccess.OVERLAY -> Settings.canDrawOverlays(context)
            DeviceAccess.ASSISTANT -> {
                val roles = context.getSystemService(RoleManager::class.java)
                if (roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true) roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)
                else VoiceInteractionService.isActiveService(context, ComponentName(context, ThetaVoiceInteractionService::class.java))
            }
            DeviceAccess.MICROPHONE -> context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            DeviceAccess.NOTIFICATIONS -> context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled()?.let {
                it && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            }
            DeviceAccess.BATTERY -> context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
        }
    }.getOrNull()
}

internal fun openAppDetailsSettings(context: Context, launch: (Intent) -> Unit = context::startActivity): Boolean {
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    return runCatching { launch(details.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}

internal fun openDeviceAccess(context: Context, item: DeviceAccess, launch: (Intent) -> Unit = context::startActivity): Boolean {
    if (item == DeviceAccess.ASSISTANT) return openDefaultAssistantSettings(context, launch)
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    val target = when (item) {
        DeviceAccess.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        DeviceAccess.BATTERY -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        DeviceAccess.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, details.data)
        else -> null
    }
    return listOfNotNull(target, details).any { intent ->
        runCatching { launch(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
}

internal fun openWriteAccess(context: android.content.Context) {
    val settings = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", context.packageName, null))
    try { context.startActivity(settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (_: RuntimeException) { openAppDetailsSettings(context) }
}
