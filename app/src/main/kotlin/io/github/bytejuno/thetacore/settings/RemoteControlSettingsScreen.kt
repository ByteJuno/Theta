package io.github.bytejuno.thetacore.settings

import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.remote.RemoteControlConfig
import io.github.bytejuno.thetacore.remote.RemoteControlRuntime
import io.github.bytejuno.thetacore.remote.RemoteControlUiState
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun RemoteControlSettingsScreen(host: ThetaApplication, back: () -> Unit) {
    val context = LocalContext.current
    val runtime = remember(host) { RemoteControlRuntime.get(host) }
    val uiState by runtime.state.collectAsState()
    var copiedNotice by remember { mutableStateOf(false) }

    RemoteControlSettingsContent(
        state = uiState,
        copiedNotice = copiedNotice,
        back = back,
        onUpdate = { transform ->
            copiedNotice = false
            runtime.updateConfig(transform)
        },
        onCopyMcpUrl = { url ->
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText(url, url))
            copiedNotice = true
        },
    )
}

@Composable
internal fun RemoteControlSettingsContent(
    state: RemoteControlUiState,
    copiedNotice: Boolean,
    back: () -> Unit,
    onUpdate: ((RemoteControlConfig) -> RemoteControlConfig) -> Unit,
    onCopyMcpUrl: (String) -> Unit,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val cfg = state.config

    var portText by remember(cfg.port) { mutableStateOf(cfg.port.toString()) }
    var tokenText by remember(cfg.bearerToken) { mutableStateOf(cfg.bearerToken) }
    var passphraseText by remember(cfg.intentPassphrase) { mutableStateOf(cfg.intentPassphrase) }

    SettingsPage(strings.get(R.string.remote_ctrl_title), back) {
        if (state.recoverySuspended) {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset)) {
                    Text(
                        strings.get(R.string.remote_ctrl_recovery_paused),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        // 1. HTTP + SSE & Built-In MCP Server Card
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PermissionStatusHeading(
                    strings.get(R.string.remote_ctrl_http_title),
                    strings.get(if (state.running) R.string.remote_ctrl_status_running else R.string.remote_ctrl_status_stopped),
                    state.running,
                )
                Text(
                    strings.get(R.string.remote_ctrl_http_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SettingsCardDivider(insetStart = 0.dp)
            SettingsSwitchRow(
                title = strings.get(R.string.remote_ctrl_http_enable),
                checked = cfg.httpEnabled,
                onCheckedChange = { enabled -> onUpdate { it.copy(httpEnabled = enabled) } },
            )
            SettingsCardDivider()
            SettingsSwitchRow(
                title = strings.get(R.string.remote_ctrl_bind_lan_label),
                subtitle = strings.get(if (cfg.bindLan) R.string.remote_ctrl_bind_lan_on else R.string.remote_ctrl_bind_lan_off),
                checked = cfg.bindLan,
                onCheckedChange = { lan -> onUpdate { it.copy(bindLan = lan) } },
            )
            SettingsCardDivider(insetStart = 0.dp)
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.lanIp?.let { ip ->
                    Text(
                        strings.get(R.string.remote_ctrl_lan_ip, ip),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    strings.get(R.string.remote_ctrl_mcp_url, state.mcpUrl),
                    style = MaterialTheme.typography.labelMedium,
                )
                ThetaSecondaryButton(onClick = { onCopyMcpUrl(state.mcpUrl) }) {
                    Text(strings.get(if (copiedNotice) R.string.remote_ctrl_mcp_copied else R.string.remote_ctrl_copy_mcp))
                }
                ThetaTextField(
                    value = portText,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    onValueChange = { portText = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(strings.get(R.string.remote_ctrl_port_label)) },
                )
                ThetaTextField(
                    value = tokenText,
                    onValueChange = { tokenText = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(strings.get(R.string.remote_ctrl_token_label)) },
                    placeholder = { Text(strings.get(R.string.remote_ctrl_token_placeholder)) },
                )
                state.lastError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                ThetaPrimaryButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    val parsedPort = portText.trim().toIntOrNull() ?: cfg.port
                    onUpdate { it.copy(port = parsedPort, bearerToken = tokenText.trim()) }
                }) { Text(strings.get(R.string.remote_ctrl_save_http)) }
            }
        }

        // 2. Android Intent / Broadcast Direct Control Card
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(strings.get(R.string.remote_ctrl_intent_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    strings.get(R.string.remote_ctrl_intent_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SettingsCardDivider(insetStart = 0.dp)
            SettingsSwitchRow(
                title = strings.get(R.string.remote_ctrl_intent_enable),
                checked = cfg.intentEnabled,
                onCheckedChange = { enabled -> onUpdate { it.copy(intentEnabled = enabled) } },
            )
            SettingsCardDivider(insetStart = 0.dp)
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ThetaTextField(
                    value = passphraseText,
                    onValueChange = { passphraseText = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(strings.get(R.string.remote_ctrl_passphrase_label)) },
                    placeholder = { Text(strings.get(R.string.remote_ctrl_passphrase_placeholder)) },
                )
                ThetaPrimaryButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    onUpdate { it.copy(intentPassphrase = passphraseText.trim()) }
                }) { Text(strings.get(R.string.remote_ctrl_save_intent)) }
            }
        }
    }
}
