package io.github.bytejuno.thetacore.screen.virtualdisplay

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.PermissionStatusHeading
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.launch

@Composable
internal fun VirtualDisplayControls() {
    val context = LocalContext.current
    val runtime = remember { VirtualDisplayRuntime.get(context) }
    val enabled by runtime.preference.collectAsState()
    val state by runtime.session.state.collectAsState()
    val root by RootRuntime.readiness.collectAsState()
    val permission = remember { ShizukuAccess.get(context) }
    val shizuku by permission.state.collectAsState()
    val channel by runtime.channel.collectAsState()
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { permission.refresh() }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    ShizukuControls(shizuku, channel, saving || state.displayId != null || state.closing,
        request = permission::requestFromUser, select = { value -> scope.launch {
            saving = true; failed = false
            try { runtime.setChannel(value) } catch (_: Exception) { failed = true }
            finally { saving = false }
        } })
    val rootRecheckReady = remember(root, channel) {
        !root && channel != VirtualDisplayChannel.SHIZUKU && RootRuntime.hasPreviousConfirmation(context)
    }
    VirtualDisplayContent(enabled, state, when (channel) {
        VirtualDisplayChannel.AUTO -> root || shizuku.ready
        VirtualDisplayChannel.ROOT -> root
        VirtualDisplayChannel.SHIZUKU -> shizuku.ready
    }, saving, failed,
        change = { value -> scope.launch {
            saving = true; failed = false
            try { runtime.setPreferred(value) } catch (_: Exception) { failed = true }
            finally { saving = false }
        } }, stop = {
            val expected = runtime.session.state.value
            scope.launch { virtualDisplayTakeover(context, runtime.session).act(expected, false) }
        }, rootRecheckReady = rootRecheckReady)
}

@Composable
internal fun VirtualDisplayContent(enabled: Boolean, state: VirtualDisplayState, root: Boolean,
    saving: Boolean, failed: Boolean, change: (Boolean) -> Unit, stop: () -> Unit,
    rootRecheckReady: Boolean = false) {
    val strings = uiStrings()
    val label = strings.get(R.string.virtual_display_prefer)
    val tokens = LocalThetaThemeTokens.current
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PermissionStatusHeading(strings.get(R.string.virtual_display_title), when {
                state.closing -> strings.get(R.string.virtual_display_closing)
                state.displayId != null -> strings.get(R.string.virtual_display_running, state.displayId)
                !enabled -> strings.get(R.string.virtual_display_disabled)
                state.failure != null -> strings.get(R.string.virtual_display_failed)
                !root && rootRecheckReady -> strings.get(R.string.virtual_display_root_recheck_ready)
                !root -> strings.get(R.string.virtual_display_failed)
                else -> strings.get(R.string.virtual_display_ready)
            }, ready = enabled && !state.closing && state.failure == null && (state.displayId != null || root))
        }
        SettingsCardDivider(insetStart = 0.dp)
        SettingsSwitchRow(title = label, checked = enabled, onCheckedChange = change,
            enabled = !saving && !state.closing,
            switchModifier = Modifier.semantics { contentDescription = label })
        SettingsCardDivider(insetStart = 0.dp)
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.failure == VIRTUAL_RESTRICTED_BY_OS) Text(strings.get(R.string.virtual_restricted), color = MaterialTheme.colorScheme.error)
            Text(strings.get(R.string.virtual_shizuku_permission), style = MaterialTheme.typography.bodySmall)
            Text(strings.get(R.string.virtual_display_secure), style = MaterialTheme.typography.bodySmall)
            if (state.displayId != null) ThetaSecondaryButton(onClick = stop, enabled = !state.closing) {
                Text(strings.get(R.string.virtual_display_stop))
            }
            if (failed) Text(strings.get(R.string.virtual_display_save_failed), color = MaterialTheme.colorScheme.error)
        }
    }
}
