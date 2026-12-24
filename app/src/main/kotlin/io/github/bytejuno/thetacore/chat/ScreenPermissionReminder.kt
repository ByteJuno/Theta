package io.github.bytejuno.thetacore.chat

import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.plugin.openAccessibilitySettings
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.screen.ScreenTool
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings
import java.util.Locale

@Composable
internal fun ScreenPermissionReminder(record: InvocationRecord?, devicePermissions: () -> Unit) {
    if (record?.state != Status.FAILED || record.result?.effect != Effect.NONE) return
    if (record.input.definition?.builtinToolKey !in ScreenTool.permissionToolKeys) return
    val context = LocalContext.current
    // Stored failures keep the language of the invocation, even after an app language change.
    val configuration = LocalConfiguration.current
    val permissionErrors = remember(context, configuration) {
        listOf(Locale.ENGLISH, Locale.CHINESE).map { locale ->
            val config = Configuration(configuration).apply { setLocale(locale) }
            context.createConfigurationContext(config).getString(R.string.screen_permission_required)
        }
    }
    if (record.result?.text !in permissionErrors) return
    val root by RootRuntime.readiness.collectAsState()
    val accessibility by ThetaAccessibilityService.readiness.collectAsState()
    if (root || accessibility) return

    val strings = uiStrings()
    var launchFailed by remember(record.callId) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.get(R.string.chat_screen_permission_hint), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically) {
            ThetaSecondaryButton(onClick = { launchFailed = !openAccessibilitySettings(context) }) {
                Text(strings.get(R.string.device_accessibility_open))
            }
            ThetaTextButton(onClick = devicePermissions) { Text(strings.get(R.string.chat_device_permissions)) }
        }
        if (launchFailed) Text(strings.get(R.string.plugin_env_settings_unavailable), color = MaterialTheme.colorScheme.error)
    }
}
