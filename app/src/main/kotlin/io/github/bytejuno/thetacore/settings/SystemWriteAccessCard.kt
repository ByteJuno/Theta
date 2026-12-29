package io.github.bytejuno.thetacore.settings

import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun SystemWriteAccessCard() {
    val context = LocalContext.current
    val strings = uiStrings()
    var enabled by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        enabled = Settings.System.canWrite(context)
        onPauseOrDispose { }
    }
    PermissionCard(R.string.device_settings_title,
        if (enabled) R.string.system_settings_ready else R.string.system_settings_not_ready, enabled) {
        Text(strings.get(R.string.device_settings_hint), style = MaterialTheme.typography.bodySmall)
        ThetaTextButton(onClick = { openWriteAccess(context) }) { Text(strings.get(R.string.device_settings_manage)) }
    }
}
