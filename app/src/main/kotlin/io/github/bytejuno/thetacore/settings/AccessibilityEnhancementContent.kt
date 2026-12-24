package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.root.RootPermissionCheck
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AccessibilityEnhancementControls() {
    val context = LocalContext.current
    val runtime = remember(context) { AccessibilityEnhancerRuntime.get(context) }
    val enabled by runtime.store.enabled.collectAsState()
    val optOutPending by runtime.store.optOutPending.collectAsState()
    val rootState by RootRuntime.permissionCheck.collectAsState()
    var granted by remember { mutableStateOf(hasWriteSecureSettings(context)) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = hasWriteSecureSettings(context)
        scope.launch { withContext(Dispatchers.IO) { runtime.store.load() } }
    }
    fun save(value: Boolean) {
        if (saving) return
        saving = true
        if (!value) runtime.store.stopAutomatically()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { runtime.store.setEnabled(value) }
                message = if (value) R.string.accessibility_enhancer_saved_on else R.string.accessibility_enhancer_saved_off
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) { message = R.string.accessibility_enhancer_save_failed
            } finally { saving = false }
        }
    }
    AccessibilityEnhancementContent(granted, enabled, busy || rootState.inFlight, saving, message,
        accessibilityAdbCommand(context.packageName),
        restart = {
            scope.launch {
                busy = true
                try { message = runtime.restart().message } finally {
                    granted = hasWriteSecureSettings(context)
                    busy = false
                }
            }
        }, grant = {
            scope.launch {
                busy = true
                try {
                    message = when (RootRuntime.grantAccessibilityEnhancement(context)) {
                        RootPermissionCheck.CONFIRMED -> R.string.accessibility_enhancer_granted
                        RootPermissionCheck.DENIED -> R.string.device_root_denied
                        RootPermissionCheck.TIMED_OUT -> R.string.device_root_timeout
                        RootPermissionCheck.UNAVAILABLE -> R.string.device_root_unavailable
                        RootPermissionCheck.CANCELLED -> R.string.device_root_cancelled
                        else -> R.string.accessibility_enhancer_grant_failed
                    }
                } finally {
                    granted = hasWriteSecureSettings(context)
                    busy = false
                }
            }
        }, toggle = ::save)
    if (optOutPending && !saving) {
        ThetaTextButton(onClick = { save(false) }) {
            Text(uiStrings().get(R.string.accessibility_enhancer_retry_off))
        }
    }
}

@Composable
internal fun AccessibilityEnhancementContent(granted: Boolean, enabled: Boolean, busy: Boolean,
    saving: Boolean, message: Int?, adbCommand: String, restart: () -> Unit, grant: () -> Unit,
    toggle: (Boolean) -> Unit,
) {
    val strings = uiStrings()
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val keepAliveLabel = strings.get(R.string.accessibility_enhancer_keep_alive)
    val tokens = LocalThetaThemeTokens.current
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PermissionStatusHeading(strings.get(R.string.system_settings_accessibility_enhancement),
                strings.get(if (granted) R.string.system_settings_granted else R.string.system_settings_not_granted), granted)
            if (granted) {
                ThetaPrimaryButton(onClick = restart, enabled = !busy) { Text(strings.get(R.string.accessibility_enhancer_restart)) }
            } else {
                Text(strings.get(R.string.accessibility_enhancer_grant_help), style = MaterialTheme.typography.bodySmall)
                ThetaSecondaryButton(onClick = grant, enabled = !busy) { Text(strings.get(R.string.accessibility_enhancer_grant_root)) }
                SettingsCodeBlock(adbCommand,
                    copyLabel = strings.get(if (copied) R.string.accessibility_enhancer_copied else R.string.accessibility_enhancer_copy),
                    onCopy = { clipboard.setText(AnnotatedString(adbCommand)); copied = true })
            }
        }
        if (granted || enabled) {
            SettingsCardDivider(insetStart = 0.dp)
            SettingsSwitchRow(title = keepAliveLabel, checked = enabled, onCheckedChange = toggle,
                enabled = !saving && (granted || enabled),
                subtitle = strings.get(R.string.accessibility_enhancer_keep_alive_help),
                switchModifier = Modifier.semantics { contentDescription = keepAliveLabel })
        }
        if (busy || saving || message != null) {
            SettingsCardDivider(insetStart = 0.dp)
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy || saving) ThetaLinearProgress(Modifier.fillMaxWidth())
                message?.let { Text(strings.get(it), style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

private val AccessibilityEnhancementResult.message: Int get() = when (this) {
    AccessibilityEnhancementResult.ENABLED, AccessibilityEnhancementResult.ALREADY_CONNECTED -> R.string.accessibility_enhancer_ready
    AccessibilityEnhancementResult.MISSING_PERMISSION -> R.string.accessibility_enhancer_not_granted
    AccessibilityEnhancementResult.REBIND_TIMED_OUT -> R.string.accessibility_enhancer_timeout
    AccessibilityEnhancementResult.WRITE_FAILED -> R.string.accessibility_enhancer_write_failed
    AccessibilityEnhancementResult.DISABLED -> R.string.accessibility_enhancer_saved_off
    AccessibilityEnhancementResult.COOLING_DOWN -> R.string.accessibility_enhancer_cooling
}
