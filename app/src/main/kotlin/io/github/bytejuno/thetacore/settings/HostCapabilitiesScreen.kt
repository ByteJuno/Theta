package io.github.bytejuno.thetacore.settings

import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import io.github.bytejuno.thetacore.terminal.LINUX_SELF_TEST_COMMAND
import io.github.bytejuno.thetacore.terminal.LinuxRuntimeMode
import io.github.bytejuno.thetacore.terminal.TerminalRuntime
import io.github.bytejuno.thetacore.terminal.isValidProotSha256
import io.github.bytejuno.thetacore.terminal.linuxArchiveProfile
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.terminalExecRequest
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class HostPanel(val label: Int) {
    MODE(R.string.host_cap_tab_mode),
    INSTALL(R.string.host_cap_tab_install),
    TOOLS(R.string.host_cap_tab_tools),
    FILES(R.string.host_cap_tab_files),
    BROWSER(R.string.host_cap_tab_browser),
}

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
    var archiveSha by remember(selectedProfile.id) { mutableStateOf("") }
    val invalidArchiveSha = archiveSha.isNotBlank() && !isValidProotSha256(archiveSha.trim())
    var rootReady by remember { mutableStateOf<Boolean?>(null) }
    var rootProbing by remember { mutableStateOf(false) }
    var prootPathInput by remember(linuxState.configuredProotPath) { mutableStateOf(linuxState.configuredProotPath.orEmpty()) }
    var prootError by remember { mutableStateOf<String?>(null) }
    var prootDownloadOpen by remember { mutableStateOf(false) }
    var prootDownloadUrl by remember { mutableStateOf("") }
    var prootSha256 by remember { mutableStateOf("") }
    var customArchiveOpen by remember { mutableStateOf(false) }
    var selfTestResult by remember(linuxState.active, linuxState.runtimeMode, linuxState.prootPath) {
        mutableStateOf<String?>(null)
    }
    val active = linuxState.active
    var confirmRemoveLinux by remember(active) { mutableStateOf(false) }
    val shaInvalid = prootSha256.isNotEmpty() && !isValidProotSha256(prootSha256.trim())
    var linuxActionBusy by remember { mutableStateOf(false) }
    var linuxActionError by remember { mutableStateOf<String?>(null) }
    val linuxControlsEnabled = !linuxActionBusy && !linuxState.installing

    fun runLinuxAction(onError: (String) -> Unit = { linuxActionError = it }, action: suspend () -> Unit) {
        linuxActionBusy = true
        linuxActionError = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onError(error.message ?: error.javaClass.simpleName)
            } finally {
                linuxActionBusy = false
            }
        }
    }

    suspend fun recheckRoot() {
        rootProbing = true
        try {
            rootReady = terminalRuntime.probeRootAvailable()
        } finally {
            rootProbing = false
        }
    }

    LaunchedEffect(terminalRuntime) {
        recheckRoot()
    }

    val effectiveMode = when (linuxState.runtimeMode) {
        LinuxRuntimeMode.ROOT_CHROOT -> LinuxRuntimeMode.ROOT_CHROOT
        LinuxRuntimeMode.NO_ROOT_PROOT -> LinuxRuntimeMode.NO_ROOT_PROOT
        LinuxRuntimeMode.AUTO -> if (rootReady == true) LinuxRuntimeMode.ROOT_CHROOT else LinuxRuntimeMode.NO_ROOT_PROOT
    }
    if (confirmRemoveLinux && active != null) ThetaConfirmDialog(
        title = strings.get(R.string.linux_remove_named, active.label()),
        message = strings.get(R.string.host_cap_linux_remove_confirm),
        confirmLabel = strings.get(R.string.host_cap_linux_remove),
        dismissLabel = strings.get(R.string.cancel),
        confirmEnabled = linuxControlsEnabled && linuxState.installed,
        destructive = true,
        onConfirm = {
            confirmRemoveLinux = false
            if (linuxControlsEnabled && linuxState.installed) {
                selfTestResult = null
                runLinuxAction { terminalRuntime.linuxEnvironment.remove(active) }
            }
        },
        onDismiss = { confirmRemoveLinux = false },
    )
    var panel by rememberSaveable { mutableStateOf(HostPanel.MODE) }
    SettingsPage(strings.get(R.string.host_cap_title), back) {
        SettingsFilterBar(HostPanel.entries, panel, { strings.get(it.label) }) { panel = it }
        if (panel != HostPanel.FILES && panel != HostPanel.BROWSER) {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PermissionStatusHeading(
                        strings.get(R.string.host_cap_linux_title),
                        strings.get(when {
                            active != null -> R.string.host_cap_linux_installed
                            linuxState.installations.isNotEmpty() -> R.string.linux_no_selection
                            else -> R.string.host_cap_linux_not_installed
                        }),
                        linuxState.installed && !linuxState.recoverySuspended,
                    )
                    if (linuxState.installing || linuxActionBusy) {
                        ThetaLinearProgress(Modifier.fillMaxWidth())
                        linuxState.progressMessage?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    (linuxActionError ?: linuxState.lastError)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        if (panel in listOf(HostPanel.INSTALL, HostPanel.TOOLS) && linuxState.installations.isNotEmpty()) {
            LinuxSelector(
                linuxState,
                enabled = linuxControlsEnabled && !linuxState.recoverySuspended,
                onSelect = { item -> runLinuxAction { terminalRuntime.linuxEnvironment.activate(item) } },
                onRemove = { confirmRemoveLinux = true },
            )
        }
        SettingsTabBody(panel) {
            when (panel) {
                HostPanel.MODE -> {
                    SettingsSectionTitle(strings.get(R.string.host_cap_runtime_mode_title))
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(tokens.pageInset)) {
                            Text(
                                strings.get(R.string.host_cap_linux_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        SettingsCardDivider(insetStart = 0.dp)
                        SettingsRadioGroup {
                            SettingsRadioRow(
                                label = strings.get(R.string.host_cap_runtime_root),
                                selected = effectiveMode == LinuxRuntimeMode.ROOT_CHROOT,
                                enabled = linuxControlsEnabled,
                                subtitle = when {
                                    rootProbing -> strings.get(R.string.host_cap_runtime_root_probing)
                                    rootReady == true -> strings.get(R.string.host_cap_runtime_root_ready)
                                    else -> strings.get(R.string.host_cap_runtime_root_missing)
                                },
                                onClick = {
                                    runLinuxAction { terminalRuntime.linuxEnvironment.setRuntimeMode(LinuxRuntimeMode.ROOT_CHROOT) }
                                },
                            )
                            SettingsCardDivider()
                            SettingsRadioRow(
                                label = strings.get(R.string.host_cap_runtime_proot),
                                selected = effectiveMode == LinuxRuntimeMode.NO_ROOT_PROOT,
                                enabled = linuxControlsEnabled,
                                subtitle = linuxState.prootPath?.let { strings.get(R.string.host_cap_runtime_proot_ready, it) }
                                    ?: strings.get(R.string.host_cap_runtime_proot_missing),
                                onClick = {
                                    runLinuxAction { terminalRuntime.linuxEnvironment.setRuntimeMode(LinuxRuntimeMode.NO_ROOT_PROOT) }
                                },
                            )
                        }
                        SettingsCardDivider(insetStart = 0.dp)
                        if (effectiveMode == LinuxRuntimeMode.ROOT_CHROOT) {
                            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ThetaSecondaryButton(enabled = !rootProbing, onClick = {
                                    scope.launch { recheckRoot() }
                                }) { Text(strings.get(R.string.host_cap_root_recheck)) }
                            }
                        } else {
                            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ThetaTextField(
                                    value = prootPathInput,
                                    onValueChange = { prootPathInput = it; prootError = null },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    enabled = linuxControlsEnabled,
                                    isError = prootError != null,
                                    label = { Text(strings.get(R.string.host_cap_proot_path_label)) },
                                )
                                prootError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ThetaSecondaryButton(enabled = linuxControlsEnabled && prootPathInput.isNotBlank(), onClick = {
                                        prootError = null
                                        runLinuxAction(onError = { prootError = it }) {
                                            terminalRuntime.linuxEnvironment.configureProot(prootPathInput)
                                        }
                                    }) { Text(strings.get(R.string.host_cap_proot_save)) }
                                    if (linuxState.configuredProotPath != null) {
                                        ThetaSecondaryButton(enabled = linuxControlsEnabled, onClick = {
                                            prootError = null
                                            runLinuxAction(onError = { prootError = it }) {
                                                terminalRuntime.linuxEnvironment.clearProotConfiguration()
                                                prootPathInput = ""
                                            }
                                        }) { Text(strings.get(R.string.host_cap_proot_clear)) }
                                    }
                                }
                            }
                            SettingsCardDivider(insetStart = 0.dp)
                            SettingsSwitchRow(
                                title = strings.get(R.string.host_cap_proot_download_toggle),
                                checked = prootDownloadOpen,
                                onCheckedChange = { prootDownloadOpen = it },
                                enabled = linuxControlsEnabled,
                            )
                            if (prootDownloadOpen) {
                                SettingsCardDivider(insetStart = 0.dp)
                                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    ThetaTextField(
                                        value = prootDownloadUrl,
                                        onValueChange = { prootDownloadUrl = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        enabled = linuxControlsEnabled,
                                        label = { Text(strings.get(R.string.host_cap_proot_download_url)) },
                                    )
                                    ThetaTextField(
                                        value = prootSha256,
                                        isError = shaInvalid,
                                        supportingText = if (shaInvalid) ({ Text(strings.get(R.string.host_cap_sha256_invalid)) }) else null,
                                        onValueChange = { prootSha256 = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        enabled = linuxControlsEnabled,
                                        label = { Text(strings.get(R.string.host_cap_proot_sha256)) },
                                    )
                                    ThetaSecondaryButton(enabled = linuxControlsEnabled && !linuxState.recoverySuspended &&
                                        prootDownloadUrl.isNotBlank() && isValidProotSha256(prootSha256.trim()), onClick = {
                                        prootError = null
                                        runLinuxAction(onError = { prootError = it }) {
                                            terminalRuntime.linuxEnvironment.installProot(prootDownloadUrl.trim(), prootSha256.trim())
                                        }
                                    }) { Text(strings.get(R.string.host_cap_proot_download)) }
                                    Text(strings.get(R.string.host_cap_proot_wx_note), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (linuxState.recoverySuspended) {
                            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    strings.get(R.string.host_cap_recovery_suspended),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
                HostPanel.INSTALL -> {
                    SettingsSectionTitle(strings.get(R.string.host_cap_distribution_install_title))
                    Text(strings.get(R.string.linux_install_hint), style = MaterialTheme.typography.bodySmall)
                    SettingsCard {
                        SettingsRadioGroup {
                            DEFAULT_LINUX_PROFILES.forEachIndexed { index, profile ->
                                if (index > 0) SettingsCardDivider()
                                SettingsRadioRow(
                                    label = profile.displayName,
                                    selected = selectedProfile.id == profile.id,
                                    enabled = linuxControlsEnabled,
                                    subtitle = strings.get(if (index == 0)
                                        R.string.host_cap_linux_alpine_license else R.string.host_cap_linux_ubuntu_license),
                                    onClick = { selectedProfile = profile },
                                )
                            }
                        }
                        SettingsCardDivider()
                        SettingsSwitchRow(
                            title = strings.get(R.string.host_cap_linux_custom_url_toggle),
                            checked = customArchiveOpen,
                            onCheckedChange = { customArchiveOpen = it },
                            enabled = linuxControlsEnabled,
                        )
                        SettingsCardDivider(insetStart = 0.dp)
                        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (customArchiveOpen) ThetaTextField(
                                value = archiveUrlInput,
                                onValueChange = { archiveUrlInput = it; archiveSha = "" },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                enabled = linuxControlsEnabled,
                                label = { Text(strings.get(R.string.host_cap_linux_url_label)) },
                            )
                            val pinned = DEFAULT_LINUX_PROFILES.firstOrNull {
                                it.defaultArchiveUrl == (if (customArchiveOpen) archiveUrlInput.trim() else selectedProfile.defaultArchiveUrl)
                            }
                            if (pinned != null) {
                                Text(strings.get(R.string.linux_pinned_sha, pinned.defaultSha256.orEmpty()),
                                    style = MaterialTheme.typography.bodySmall)
                            } else {
                                ThetaTextField(
                                    value = archiveSha, onValueChange = { archiveSha = it },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                                    enabled = linuxControlsEnabled, isError = invalidArchiveSha,
                                    label = { Text(strings.get(R.string.linux_custom_sha)) },
                                )
                                if (archiveSha.isBlank()) Text(strings.get(R.string.linux_no_sha),
                                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            val url = if (customArchiveOpen) archiveUrlInput.trim() else selectedProfile.defaultArchiveUrl
                            val digest = pinned?.defaultSha256 ?: archiveSha.trim().ifEmpty { null }
                            val profile = linuxArchiveProfile(url, digest)
                            val replacement = linuxState.replacementFor(profile)
                            val reviewed = linuxState.installations
                            var replace by remember(url, digest, reviewed) { mutableStateOf(false) }
                            val canInstall = linuxControlsEnabled && !linuxState.recoverySuspended &&
                                url.isNotBlank() && (pinned != null || !invalidArchiveSha)
                            fun install() {
                                selfTestResult = null
                                runLinuxAction {
                                    terminalRuntime.linuxEnvironment.installFromUrl(profile, url, digest, reviewed)
                                }
                            }
                            ThetaPrimaryButton(
                                enabled = canInstall,
                                onClick = { if (replacement == null) install() else replace = true },
                            ) {
                                Text(strings.get(if (replacement != null) R.string.host_cap_linux_reinstall else R.string.host_cap_linux_install))
                            }
                            if (replace && replacement != null) ThetaConfirmDialog(
                                title = strings.get(R.string.host_cap_linux_reinstall),
                                message = strings.get(R.string.linux_replace_named, replacement.label()),
                                confirmLabel = strings.get(R.string.host_cap_linux_reinstall),
                                dismissLabel = strings.get(R.string.cancel),
                                confirmEnabled = canInstall,
                                destructive = true,
                                onDismiss = { replace = false },
                                onConfirm = { replace = false; if (canInstall) install() },
                            )
                        }
                    }
                }
                HostPanel.TOOLS -> {
                    SettingsSectionTitle(strings.get(R.string.host_cap_tools_test_title))
                    SettingsCard {
                        if (active != null) {
                            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    strings.get(R.string.host_cap_linux_tools, linuxState.availableTools.sorted().joinToString()
                                        .ifEmpty { strings.get(R.string.none) }),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                ThetaSecondaryButton(enabled = linuxControlsEnabled && !linuxState.recoverySuspended, onClick = {
                                    selfTestResult = null
                                    runLinuxAction(onError = { selfTestResult = it }) {
                                        val result = terminalRuntime.executor.exec(terminalExecRequest(LINUX_SELF_TEST_COMMAND) {
                                            mode = TerminalMode.LINUX
                                            timeoutMs = 10_000
                                        })
                                        selfTestResult = listOf(
                                            result.stdout.trim(), result.stderr.trim(), result.error.orEmpty().trim(),
                                            when {
                                                result.timedOut -> strings.get(R.string.host_cap_linux_test_timeout)
                                                result.cancelled -> strings.get(R.string.host_cap_linux_test_cancelled)
                                                else -> strings.get(R.string.host_cap_linux_test_exit, result.exitCode?.toString().orEmpty())
                                            },
                                        ).filter { it.isNotBlank() }.joinToString(System.lineSeparator())
                                    }
                                }) { Text(strings.get(R.string.host_cap_linux_self_test)) }
                                LinuxPackageActions(linuxState, linuxControlsEnabled && !linuxState.recoverySuspended,
                                    onRefresh = {
                                        runLinuxAction {
                                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                terminalRuntime.linuxEnvironment.refresh()
                                            }
                                        }
                                    },
                                    onInstall = { command ->
                                        selfTestResult = null
                                        runLinuxAction {
                                            val env = terminalRuntime.linuxEnvironment
                                            env.acquireContainer(active).use {
                                                check(!env.state.value.recoverySuspended)
                                                val result = terminalRuntime.executor.exec(terminalExecRequest(command) {
                                                    mode = TerminalMode.LINUX
                                                    timeoutMs = 600_000
                                                })
                                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { env.refresh() }
                                                val label = if (result.isSuccess) R.string.linux_packages_done else R.string.linux_packages_failed
                                                selfTestResult = listOf(strings.get(label), result.error.orEmpty(),
                                                    result.stderr.takeLast(1500), result.stdout.takeLast(1500))
                                                    .filter { it.isNotBlank() }.joinToString(System.lineSeparator())
                                            }
                                        }
                                    },
                                )
                                selfTestResult?.let {
                                    SettingsCodeBlock(it)
                                }
                            }
                            SettingsCardDivider(insetStart = 0.dp)
                        }
                        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                strings.get(R.string.host_cap_terminal_sessions, activeSessions),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (activeSessions > 0) {
                                ThetaSecondaryButton(onClick = {
                                    scope.launch {
                                        try {
                                            terminalRuntime.executor.stopAllConsoleSessions()
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            linuxActionError = error.message ?: error.javaClass.simpleName
                                        }
                                    }
                                }) { Text(strings.get(R.string.host_cap_terminal_stop_all)) }
                            }
                        }
                    }
                }
                HostPanel.FILES -> {
                    if (linuxState.installations.isNotEmpty() && linuxControlsEnabled && !linuxState.recoverySuspended) {
                        LinuxFileBrowser(terminalRuntime.linuxEnvironment, linuxState)
                    }
                    SettingsSectionTitle(strings.get(R.string.host_cap_workspace_title))
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            ThetaTextField(
                                value = customWorkspaceInput,
                                isError = workspaceError != null,
                                onValueChange = { customWorkspaceInput = it; workspaceError = null },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text(strings.get(R.string.host_cap_workspace_custom_label)) },
                                placeholder = { Text(workspaceConfig.defaultRootPath) },
                            )
                            workspaceError?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                }
                HostPanel.BROWSER -> {
                    SettingsSectionTitle(strings.get(R.string.host_cap_browser_title))
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                modifier = Modifier.fillMaxWidth(),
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
        }
    }
}
