package io.github.bytejuno.thetacore.automation

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun TaskAlarmOptions(exact: Boolean, enabled: Boolean, select: (Boolean) -> Unit) {
    val strings = uiStrings()
    SettingsCard {
        SettingsSwitchRow(strings.get(R.string.task_alarm_option), exact, select,
            subtitle = strings.get(R.string.task_alarm_description), enabled = enabled)
        if (exact) {
            SettingsCardDivider()
            TaskAlarmLink(selected = true)
        }
    }
}

@Composable
internal fun TaskAlarmAccess(selected: Boolean = false) {
    SettingsCard { TaskAlarmLink(selected) }
}

@Composable
internal fun TaskAlarmLink(selected: Boolean = false) {
    val context = LocalContext.current
    val strings = uiStrings()
    val active = LocalThetaPageActive.current
    var allowed by remember(context) { mutableStateOf<Boolean?>(null) }
    var error by remember { mutableStateOf(false) }
    LifecycleResumeEffect(active, context) {
        if (active) allowed = TaskAlarm.allowed(context)
        onPauseOrDispose { }
    }
    SettingsLink(strings.get(R.string.task_alarm_title), strings.get(when (allowed) {
        true -> if (selected) R.string.task_alarm_selected else R.string.task_alarm_supported
        false -> R.string.task_alarm_fallback
        null -> R.string.device_access_unknown
    })) { error = !TaskAlarm.open(context) }
    if (error) Text(strings.get(R.string.device_settings_failed), color = MaterialTheme.colorScheme.error)
}
