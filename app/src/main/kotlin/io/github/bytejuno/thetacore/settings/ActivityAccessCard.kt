package io.github.bytejuno.thetacore.settings

import android.content.Intent
import android.os.Build
import android.provider.Settings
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
internal fun ActivityAccessCard() {
    val context = LocalContext.current
    val strings = uiStrings()
    val store = remember(context) { AndroidActivityStore(context.applicationContext) }
    var active by remember { mutableStateOf(emptySet<ActivityKind>()) }
    var failed by remember { mutableStateOf<ActivityKind?>(null) }
    var health by remember { mutableStateOf(false) }
    fun refresh() {
        active = ActivityKind.entries.filterTo(mutableSetOf(), store::allowed)
    }
    fun change(kind: ActivityKind, enabled: Boolean) {
        store.toggle(kind, enabled)
        refresh()
        failed = kind.takeIf { enabled && kind !in active }
    }
    LifecycleResumeEffect(context) {
        refresh()
        onPauseOrDispose { }
    }
    PermissionCard(R.string.activity_title,
        if (active.isEmpty()) R.string.system_settings_not_ready else R.string.system_settings_ready, active.isNotEmpty()) {
        Text(strings.get(R.string.activity_help), style = MaterialTheme.typography.bodySmall)
        ActivityKind.entries.forEach { kind ->
            key(kind) {
                if (kind == ActivityKind.STEPS) {
                    ThetaTextButton(onClick = { health = !health }, enabled = Build.VERSION.SDK_INT >= 34) {
                        Text(strings.get(R.string.activity_health))
                    }
                    if (health) {
                        Text(strings.get(R.string.activity_health_policy), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (kind.healthPermission == null || health) {
                    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                        change(kind, true)
                    }
                    SettingsSwitchRow(strings.get(kind.title), kind in active, { value ->
                        failed = null
                        when {
                            !value || store.granted(kind) -> change(kind, value)
                            kind.isUsage -> {
                                failed = kind
                                runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                                    .onFailure { openAppDetailsSettings(context) }
                            }
                            else -> runCatching { launcher.launch(checkNotNull(kind.permission())) }
                                .onFailure { failed = kind }
                        }
                    }, subtitle = when {
                        kind == ActivityKind.ENVIRONMENT -> strings.get(R.string.activity_environment_hint)
                        failed != kind -> null
                        kind.isUsage -> strings.get(R.string.activity_usage_hint)
                        else -> strings.get(R.string.personal_denied)
                    })
                }
            }
        }
    }
}
