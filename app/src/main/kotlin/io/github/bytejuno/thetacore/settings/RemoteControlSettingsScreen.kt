package io.github.bytejuno.thetacore.settings

import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Icon
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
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
        historyPage = { close -> io.github.bytejuno.thetacore.mcp.McpCallHistory(host.mcp, true, close) },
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
    historyPage: (@Composable (() -> Unit) -> Unit)? = null,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val cfg = state.config
    var tokenVisible by remember { mutableStateOf(false) }
    var passphraseVisible by remember { mutableStateOf(false) }

    var portText by remember(cfg.port) { mutableStateOf(cfg.port.toString()) }
    var tokenText by remember(cfg.bearerToken) { mutableStateOf(cfg.bearerToken) }
    var passphraseText by remember(cfg.intentPassphrase) { mutableStateOf(cfg.intentPassphrase) }
    var history by remember { mutableStateOf(false) }
    if (history && historyPage != null) {
        historyPage { history = false }
        return
    }

    val parsedPort = portText.trim().toIntOrNull()
    val portInvalid = parsedPort == null || parsedPort !in 1024..65535

    SettingsPage(strings.get(R.string.remote_ctrl_title), back, headerAction = {
        if (historyPage != null) ThetaTextButton(onClick = {
            tokenVisible = false
            passphraseVisible = false
            history = true
        }) { Text(strings.get(R.string.mcp_calls_title)) }
    }) {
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
            ThetaExpandable(cfg.httpEnabled) {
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
                    SettingsCodeBlock(
                        text = strings.get(R.string.remote_ctrl_mcp_url, state.mcpUrl),
                        copyLabel = strings.get(if (copiedNotice) R.string.remote_ctrl_mcp_copied else R.string.remote_ctrl_copy_mcp),
                        onCopy = { onCopyMcpUrl(state.mcpUrl) },
                    )
                    ThetaTextField(
                        value = portText,
                        isError = portInvalid,
                        supportingText = if (portInvalid) ({ Text(strings.get(R.string.remote_ctrl_port_invalid)) }) else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        onValueChange = { portText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(strings.get(R.string.remote_ctrl_port_label)) },
                    )
                    ThetaTextField(
                        value = tokenText,
                        visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            ThetaIconButton(onClick = { tokenVisible = !tokenVisible }) {
                                Icon(painterResource(if (tokenVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                                    strings.get(if (tokenVisible) R.string.remote_ctrl_hide_token else R.string.remote_ctrl_show_token))
                            }
                        },
                        onValueChange = { tokenText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(strings.get(R.string.remote_ctrl_token_label)) },
                        placeholder = { Text(strings.get(R.string.remote_ctrl_token_placeholder)) },
                    )
                    state.lastError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    ThetaPrimaryButton(modifier = Modifier.fillMaxWidth(), enabled = !portInvalid, onClick = {
                        val validPort = portText.trim().toIntOrNull()?.takeIf { it in 1024..65535 }
                        if (validPort != null) onUpdate { it.copy(port = validPort, bearerToken = tokenText.trim()) }
                    }) { Text(strings.get(R.string.remote_ctrl_save_http)) }
                }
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
            ThetaExpandable(cfg.intentEnabled) {
                SettingsCardDivider(insetStart = 0.dp)
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ThetaTextField(
                        value = passphraseText,
                        visualTransformation = if (passphraseVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            ThetaIconButton(onClick = { passphraseVisible = !passphraseVisible }) {
                                Icon(painterResource(if (passphraseVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                                    strings.get(if (passphraseVisible) R.string.remote_ctrl_hide_passphrase else R.string.remote_ctrl_show_passphrase))
                            }
                        },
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
}
