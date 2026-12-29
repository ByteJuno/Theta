package io.github.bytejuno.thetacore.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.calendar.agendaAllowed
import io.github.bytejuno.thetacore.calendar.setAgendaAllowed
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun CalendarAccessCard() {
    val context = LocalContext.current
    val strings = uiStrings()
    var read by remember { mutableStateOf(false) }
    var write by remember { mutableStateOf(false) }
    fun refresh() {
        read = context.agendaAllowed(false)
        write = context.agendaAllowed(true)
    }
    fun change(edit: Boolean, value: Boolean) {
        context.setAgendaAllowed(edit, value)
        refresh()
    }
    LifecycleResumeEffect(context) {
        refresh()
        onPauseOrDispose { }
    }
    val reader = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { change(false, it) }
    val writer = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { change(true, it && read) }
    val status = when {
        write -> R.string.calendar_enabled
        read -> R.string.calendar_read_only
        else -> R.string.calendar_off
    }
    PermissionCard(R.string.calendar_title, status, read) {
        Text(strings.get(R.string.calendar_hint), style = MaterialTheme.typography.bodySmall)
        SettingsSwitchRow(strings.get(R.string.calendar_read), read, {
            if (it) reader.launch(Manifest.permission.READ_CALENDAR) else change(false, false)
        })
        SettingsSwitchRow(strings.get(R.string.calendar_write), write, {
            if (it) writer.launch(Manifest.permission.WRITE_CALENDAR) else change(true, false)
        }, enabled = read)
        ThetaTextButton(onClick = { openAppDetailsSettings(context) }) {
            Text(strings.get(R.string.calendar_permission))
        }
    }
}
