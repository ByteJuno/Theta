package io.github.bytejuno.thetacore.settings

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.notification.TaskChannel
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings

internal enum class DeliveryState(val label: Int, val available: Boolean = false) {
    ON(R.string.delivery_on, true), LOW(R.string.delivery_low, true), OFF(R.string.delivery_off),
    GROUP(R.string.delivery_group), NEW(R.string.delivery_new), UNKNOWN(R.string.device_access_unknown),
}

internal data class DeliveryStatus(val app: Boolean?, val channels: Map<TaskChannel, DeliveryState>,
    val live: DeliveryState? = null)

/** Reading status never creates a channel or requests notification permission. */
internal fun deliveryStatus(context: Context, app: Boolean?): DeliveryStatus {
    val manager = runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull()
    val channels = TaskChannel.entries.associateWith { item ->
        runCatching {
            val channel = manager?.getNotificationChannel(item.id)
            when {
                manager == null -> DeliveryState.UNKNOWN
                channel == null -> DeliveryState.NEW
                channel.importance == NotificationManager.IMPORTANCE_NONE -> DeliveryState.OFF
                channel.group?.let { manager.getNotificationChannelGroup(it)?.isBlocked } == true -> DeliveryState.GROUP
                channel.importance in NotificationManager.IMPORTANCE_MIN..NotificationManager.IMPORTANCE_LOW -> DeliveryState.LOW
                channel.importance >= NotificationManager.IMPORTANCE_DEFAULT -> DeliveryState.ON
                else -> DeliveryState.UNKNOWN
            }
        }.getOrDefault(DeliveryState.UNKNOWN)
    }
    val live = if (Build.VERSION.SDK_INT < 36) null else runCatching {
        when (manager?.canPostPromotedNotifications()) {
            true -> DeliveryState.ON
            false -> DeliveryState.OFF
            null -> DeliveryState.UNKNOWN
        }
    }.getOrDefault(DeliveryState.UNKNOWN)
    return DeliveryStatus(app, channels, live)
}

internal fun openDeliverySettings(context: Context, item: TaskChannel?, launch: (Intent) -> Unit = context::startActivity): Boolean {
    if (item != null && runCatching {
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        if (manager.getNotificationChannel(item.id) == null) manager.createNotificationChannel(item.channel(context))
        launch(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, item.id))
    }.isSuccess) return true
    return openDeviceAccess(context, DeviceAccess.NOTIFICATIONS, launch)
}

@Composable
internal fun rememberDeliveryStatus(app: Boolean?): DeliveryStatus {
    val context = LocalContext.current
    val active = LocalThetaPageActive.current
    var status by remember(context) { mutableStateOf(DeliveryStatus(null, emptyMap())) }
    LifecycleResumeEffect(context, app, active) {
        if (active) status = deliveryStatus(context, app)
        onPauseOrDispose { }
    }
    return status
}

@Composable
internal fun deliverySummary(status: DeliveryStatus): String {
    val strings = uiStrings()
    val states = status.channels.values
    return when {
        status.app == false -> strings.get(R.string.delivery_unavailable)
        status.app == null || states.any { it == DeliveryState.UNKNOWN } -> strings.get(R.string.device_access_unknown)
        else -> strings.get(R.string.delivery_summary, states.count { it != DeliveryState.NEW },
            states.count { it == DeliveryState.OFF || it == DeliveryState.GROUP })
    }
}

@Composable
internal fun NotificationDeliverySettings(status: DeliveryStatus, launch: ((TaskChannel?) -> Boolean)? = null) {
    val context = LocalContext.current
    val strings = uiStrings()
    var failed by remember { mutableStateOf(false) }
    fun open(channel: TaskChannel?) {
        failed = !(launch?.invoke(channel) ?: openDeliverySettings(context, channel))
    }
    SettingsCard {
        DeliveryRow(R.string.delivery_app, R.string.delivery_note, when (status.app) {
            true -> DeliveryState.ON
            false -> DeliveryState.OFF
            null -> DeliveryState.UNKNOWN
        }) { open(null) }
        status.live?.let { live ->
            SettingsCardDivider()
            DeliveryRow(R.string.delivery_live, R.string.delivery_live_hint, live, status.app == false) { open(null) }
        }
    }
    if (failed) Text(strings.get(R.string.device_settings_failed), color = MaterialTheme.colorScheme.error)
    SettingsSectionTitle(strings.get(R.string.delivery_list))
    SettingsItemGroup(TaskChannel.entries.size) { index ->
        val item = TaskChannel.entries[index]
        val description = when (item) {
            TaskChannel.RUNNING -> R.string.delivery_running
            TaskChannel.ATTENTION -> R.string.delivery_waiting
            TaskChannel.RESULTS -> R.string.delivery_results
            TaskChannel.QUIET -> R.string.delivery_quiet
            TaskChannel.SCHEDULES -> R.string.delivery_scheduled
        }
        DeliveryRow(item.title, description, status.channels[item] ?: DeliveryState.UNKNOWN, status.app == false) {
            open(if (status.app == false) null else item)
        }
    }
    SettingsHintText(strings.get(R.string.delivery_hint))
}

@Composable
private fun DeliveryRow(title: Int, hint: Int, state: DeliveryState, blocked: Boolean = false, open: () -> Unit) {
    val strings = uiStrings()
    val compact = LocalDensity.current.fontScale > 1.25f
    val label = strings.get(if (blocked && state.available) R.string.delivery_blocked else state.label)
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).clickable(role = Role.Button, onClick = open)
        .padding(horizontal = LocalThetaThemeTokens.current.pageInset, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(strings.get(title), style = MaterialTheme.typography.titleMedium)
            Text(strings.get(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (compact) SettingsStatusBadge(label, state.available && !blocked)
        }
        if (!compact) Box(Modifier.widthIn(max = 102.dp)) { SettingsStatusBadge(label, state.available && !blocked) }
        Icon(painterResource(R.drawable.ic_settings_open_external), strings.get(R.string.system_settings_external),
            Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
