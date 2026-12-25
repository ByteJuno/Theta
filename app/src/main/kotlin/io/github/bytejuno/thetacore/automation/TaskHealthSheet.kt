package io.github.bytejuno.thetacore.automation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.notification.TaskChannel
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun TaskHealthSheet(tasks: List<ScheduledTask>, dismiss: () -> Unit) {
    val strings = uiStrings()
    val context = LocalContext.current
    val active = LocalThetaPageActive.current
    var access by remember(context) { mutableStateOf(emptyMap<DeviceAccess, Boolean?>()) }
    var channel by remember(context) { mutableStateOf(DeliveryState.UNKNOWN) }
    var failed by remember { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(false) }
    fun refresh() {
        access = deviceAccessSnapshot(context)
        channel = deliveryStatus(context, access[DeviceAccess.NOTIFICATIONS]).channels.getValue(TaskChannel.SCHEDULES)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    LifecycleResumeEffect(active, context) {
        if (active) refresh()
        onPauseOrDispose { }
    }
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()
            .padding(horizontal = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.task_health_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(onClick = dismiss) { Text(strings.get(R.string.close)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val count = tasks.count { it.enabled }
                val eventCount = tasks.count { it.enabled && it.isEventDriven }
                SettingsHintText(if (count == 0) strings.get(R.string.task_health_empty) else
                    strings.get(R.string.task_health_count, count, tasks.count { it.enabled && !it.isEventDriven && it.schedule.exactWakeup }))
                if (eventCount > 0) SettingsHintText(strings.get(R.string.task_event_health_count, eventCount))
                SettingsCard {
                    TaskAlarmLink()
                    SettingsCardDivider()
                    SettingsLink(strings.get(R.string.device_access_battery), strings.get(when (access[DeviceAccess.BATTERY]) {
                        true -> R.string.background_exempt
                        false -> R.string.background_optimized
                        null -> R.string.device_access_unknown
                    })) { failed = !openDeviceAccess(context, DeviceAccess.BATTERY) }
                }
                SettingsCard {
                    val app = access[DeviceAccess.NOTIFICATIONS]
                    SettingsLink(strings.get(R.string.delivery_app), strings.get(when (app) {
                        true -> R.string.delivery_on
                        false -> R.string.automation_notification_off
                        null -> R.string.device_access_unknown
                    })) {
                        if (!requested && app == false && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                            requested = true
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else failed = !openDeliverySettings(context, null)
                    }
                    SettingsCardDivider()
                    SettingsLink(strings.get(R.string.task_health_channel), strings.get(
                        if (channel == DeliveryState.NEW) R.string.task_health_channel_new else channel.label
                    )) { failed = !openDeliverySettings(context, TaskChannel.SCHEDULES) }
                }
                if (tasks.any { it.isEventDriven }) {
                    TaskEventHealthCard(tasks) { failed = true }
                }
                if (failed) Text(strings.get(R.string.device_settings_failed), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
