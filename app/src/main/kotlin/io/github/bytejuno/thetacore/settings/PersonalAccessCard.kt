package io.github.bytejuno.thetacore.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.personal.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun PersonalAccessCard() {
    val context = LocalContext.current
    val strings = uiStrings()
    val store = remember(context) { AndroidPersonalStore(context.applicationContext) }
    var active by remember { mutableStateOf(emptySet<PersonalSource>()) }
    var denied by remember { mutableStateOf<PersonalSource?>(null) }
    fun refresh() {
        active = PersonalSource.entries.filterTo(mutableSetOf(), store::allowed)
    }
    fun change(source: PersonalSource, value: Boolean) {
        store.toggle(source, value)
        refresh()
        denied = source.takeIf { value && it !in active }
    }
    LifecycleResumeEffect(context) {
        refresh()
        onPauseOrDispose { }
    }
    PermissionCard(R.string.personal_title,
        if (active.isEmpty()) R.string.system_settings_not_ready else R.string.system_settings_ready, active.isNotEmpty()) {
        Text(strings.get(R.string.personal_count, active.size, PersonalSource.entries.size), style = MaterialTheme.typography.labelMedium)
        Text(strings.get(R.string.personal_help), style = MaterialTheme.typography.bodySmall)
        PersonalSource.entries.forEach { source ->
            key(source) {
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    change(source, true)
                }
                val hint = when {
                    source == PersonalSource.CALENDAR -> R.string.personal_cal_help
                    source == PersonalSource.HISTORY -> R.string.personal_history_help
                    source == PersonalSource.NOTIFICATIONS -> R.string.personal_notify_help
                    denied == source -> R.string.personal_denied
                    source.fixedOwner != null -> R.string.personal_messenger_help
                    source == PersonalSource.RECORDINGS -> R.string.personal_recordings_help
                    source == PersonalSource.IMAGES || source == PersonalSource.AUDIO -> R.string.personal_all_media_help
                    else -> null
                }
                SettingsSwitchRow(strings.get(source.titleId()), source in active, { enable ->
                    if (enable && !store.available(source) && source.permissions().isNotEmpty()) {
                        launcher.launch(source.permissions())
                    } else change(source, enable)
                }, subtitle = hint?.let { strings.get(it) })
            }
        }
        ThetaTextButton(onClick = { openAppDetailsSettings(context) }) {
            Text(strings.get(R.string.calendar_permission))
        }
    }
}
