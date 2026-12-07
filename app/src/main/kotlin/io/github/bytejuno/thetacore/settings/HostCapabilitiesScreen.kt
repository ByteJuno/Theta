package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.browser.BrowserRuntime
import io.github.bytejuno.thetacore.terminal.DEFAULT_LINUX_PROFILES
import io.github.bytejuno.thetacore.terminal.TerminalRuntime
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import kotlinx.coroutines.launch

@Composable
internal fun HostCapabilitiesScreen(host: ThetaApplication, back: () -> Unit) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val tokens = LocalThetaThemeTokens.current

    val workspaceManager = remember(host) { WorkspaceManager.get(host) }
    val terminalRuntime = remember(host) { TerminalRuntime.get(host) }
    val browserRuntime = remember(host) { BrowserRuntime.get(host) }

    val workspaceConfig by workspaceManager.config.collectAsState()
    val linuxState by terminalRuntime.linuxEnvironment.state.collectAsState()
    val activeSessions by terminalRuntime.executor.activeSessionCount.collectAsState()
    val browserState by browserRuntime.controller.state.collectAsState()

    var customWorkspaceInput by remember(workspaceConfig.customRootPath) {
        mutableStateOf(workspaceConfig.customRootPath.orEmpty())
    }
    var workspaceError by remember { mutableStateOf<String?>(null) }
    var selectedProfile by remember { mutableStateOf(DEFAULT_LINUX_PROFILES.first()) }
    var archiveUrlInput by remember(selectedProfile.id) { mutableStateOf(selectedProfile.defaultArchiveUrl) }

    SettingsPage(strings.get(R.string.host_cap_title), back) {
        // 1. Shared Workspace Card
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(strings.get(R.string.host_cap_workspace_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    strings.get(R.string.host_cap_workspace_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    strings.get(R.string.host_cap_workspace_active_path, workspaceConfig.activeRootPath),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = customWorkspaceInput,
                    onValueChange = { customWorkspaceInput = it; workspaceError = null },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(strings.get(R.string.host_cap_workspace_custom_label)) },
                    placeholder = { Text(workspaceConfig.defaultRootPath) },
                )
                workspaceError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThetaPrimaryButton(onClick = {
                        runCatching { workspaceManager.setCustomRoot(customWorkspaceInput) }
                            .onFailure { workspaceError = it.message }
                    }) { Text(strings.get(R.string.host_cap_workspace_save)) }
                    if (workspaceConfig.usingCustomRoot) {
                        ThetaSecondaryButton(onClick = {
                            workspaceManager.resetToDefault()
                            workspaceError = null
                        }) { Text(strings.get(R.string.host_cap_workspace_reset)) }
                    }
                }
            }
        }

        // 2. Local Terminal & On-Demand Linux Environment Card
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PermissionStatusHeading(
                    strings.get(R.string.host_cap_linux_title),
                    strings.get(if (linuxState.installed) R.string.host_cap_linux_installed else R.string.host_cap_linux_not_installed),
                    linuxState.installed && !linuxState.recoverySuspended,
                )
                Text(
                    strings.get(R.string.host_cap_linux_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (linuxState.recoverySuspended) {
                    Text(
                        strings.get(R.string.host_cap_recovery_suspended),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (linuxState.installed) {
                    val detectedToolsText = linuxState.availableTools
                        .takeIf { it.isNotEmpty() }
                        ?.joinToString()
                        ?: strings.get(R.string.none)
                    Text(
                        strings.get(R.string.host_cap_linux_tools, detectedToolsText),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DEFAULT_LINUX_PROFILES.forEach { profile ->
                        val active = selectedProfile.id == profile.id
                        if (active) {
                            ThetaPrimaryButton(onClick = { selectedProfile = profile }) { Text(profile.displayName) }
                        } else {
                            ThetaSecondaryButton(onClick = { selectedProfile = profile }) { Text(profile.displayName) }
                        }
                    }
                }
                Text(
                    selectedProfile.licenseNotice,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = archiveUrlInput,
                    onValueChange = { archiveUrlInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(strings.get(R.string.host_cap_linux_url_label)) },
                )
                if (linuxState.installing) {
                    ThetaLinearProgress(Modifier.fillMaxWidth())
                    linuxState.progressMessage?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                }
                linuxState.lastError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThetaPrimaryButton(
                        enabled = !linuxState.installing && !linuxState.recoverySuspended,
                        onClick = {
                            scope.launch {
                                runCatching {
                                    terminalRuntime.linuxEnvironment.installFromUrl(selectedProfile.id, archiveUrlInput)
                                }
                            }
                        },
                    ) {
                        Text(strings.get(if (linuxState.installed) R.string.host_cap_linux_reinstall else R.string.host_cap_linux_install))
                    }
                    if (linuxState.installed) {
                        ThetaSecondaryButton(
                            enabled = !linuxState.installing,
                            onClick = { scope.launch { terminalRuntime.linuxEnvironment.remove() } },
                        ) { Text(strings.get(R.string.host_cap_linux_remove)) }
                    }
                }
                Text(
                    strings.get(R.string.host_cap_terminal_sessions, activeSessions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (activeSessions > 0) {
                    ThetaSecondaryButton(onClick = {
                        scope.launch { terminalRuntime.executor.stopAllSessions() }
                    }) { Text(strings.get(R.string.host_cap_terminal_stop_all)) }
                }
            }
        }

        // 3. Built-In Shared Browser Card
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(strings.get(R.string.host_cap_browser_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    strings.get(R.string.host_cap_browser_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    strings.get(
                        R.string.host_cap_browser_current,
                        browserState.url.ifBlank { strings.get(R.string.host_cap_browser_idle_url) },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                ThetaPrimaryButton(
                    enabled = !browserState.recoverySuspended,
                    onClick = {
                        scope.launch {
                            runCatching { browserRuntime.controller.requestManualTakeover() }
                        }
                    },
                ) { Text(strings.get(R.string.host_cap_browser_open_takeover)) }
            }
        }
    }
}
