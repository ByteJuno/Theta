package io.github.bytejuno.thetacore.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.appfunctions.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun AppFunctionAccessCard() {
    val context = LocalContext.current
    val strings = uiStrings()
    var read by remember { mutableStateOf(false) }
    var write by remember { mutableStateOf(false) }
    var permitted by remember { mutableStateOf(false) }
    fun refresh() {
        read = context.appFunctionAccess(false)
        write = context.appFunctionAccess(true)
        permitted = context.canExecuteFunctions()
    }
    LifecycleResumeEffect(context) {
        refresh()
        onPauseOrDispose { }
    }
    val status = when {
        !read -> R.string.app_functions_off
        write -> R.string.app_functions_enabled
        !permitted -> R.string.app_functions_unavailable
        else -> R.string.app_functions_limited
    }
    PermissionCard(R.string.app_functions_title, status, read) {
        Text(strings.get(R.string.app_functions_hint), style = MaterialTheme.typography.bodySmall)
        SettingsSwitchRow(strings.get(R.string.app_functions_discover), read, {
            context.setFunctionAccess(false, it)
            refresh()
        })
        SettingsSwitchRow(strings.get(R.string.app_functions_allow), write, {
            context.setFunctionAccess(true, it)
            refresh()
        }, enabled = read && permitted)
        ThetaTextButton(onClick = { openAppDetailsSettings(context) }) {
            Text(strings.get(R.string.calendar_permission))
        }
    }
}
