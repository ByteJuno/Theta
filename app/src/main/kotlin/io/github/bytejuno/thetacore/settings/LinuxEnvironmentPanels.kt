package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.terminal.DEFAULT_LINUX_PROFILES
import io.github.bytejuno.thetacore.terminal.LinuxEnvironmentManager
import io.github.bytejuno.thetacore.terminal.LinuxEnvironmentState
import io.github.bytejuno.thetacore.terminal.LinuxFilePage
import io.github.bytejuno.thetacore.terminal.LinuxInstallation
import io.github.bytejuno.thetacore.terminal.LinuxMountsActive
import io.github.bytejuno.thetacore.terminal.LinuxPackage
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException

@Composable
internal fun LinuxPackageActions(
    state: LinuxEnvironmentState,
    enabled: Boolean,
    onRefresh: () -> Unit,
    onInstall: (String) -> Unit,
) {
    val strings = uiStrings()
    var preview by remember(state) { mutableStateOf<String?>(null) }
    Text(strings.get(R.string.linux_check_intro), style = MaterialTheme.typography.bodySmall)
    ThetaTextButton(enabled = enabled, onClick = onRefresh) { Text(strings.get(R.string.linux_refresh)) }
    LinuxPackage.entries.forEach { profile ->
        val title = strings.get(when (profile) {
            LinuxPackage.PYTHON -> R.string.linux_python
            LinuxPackage.NODE -> R.string.linux_node
            LinuxPackage.SSH -> R.string.linux_ssh
            LinuxPackage.SSH_SERVER -> R.string.linux_ssh_server
        })
        val missing = profile.missing(state.availableTools)
        SettingsCardDivider(insetStart = 0.dp)
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (profile == LinuxPackage.SSH_SERVER) {
            Text(strings.get(R.string.linux_ssh_server_hint), style = MaterialTheme.typography.bodySmall)
        }
        if (missing.isEmpty()) {
            Text(strings.get(R.string.linux_present), style = MaterialTheme.typography.bodySmall)
        } else {
            Text(strings.get(R.string.linux_missing, missing.joinToString()), style = MaterialTheme.typography.bodySmall)
            val command = profile.command(state.availableTools)
            if (command == null) {
                Text(strings.get(R.string.linux_unsupported_manager), style = MaterialTheme.typography.bodySmall)
            } else {
                ThetaSecondaryButton(enabled = enabled, onClick = { preview = command }) {
                    Text(strings.get(R.string.linux_review_install, title))
                }
            }
        }
    }
    preview?.let { command ->
        ThetaConfirmDialog(
            title = strings.get(R.string.linux_confirm_install),
            message = strings.get(R.string.linux_package_notice, command),
            confirmLabel = strings.get(R.string.host_cap_linux_install),
            dismissLabel = strings.get(R.string.cancel),
            confirmEnabled = enabled,
            onDismiss = { preview = null },
            onConfirm = { preview = null; if (enabled) onInstall(command) },
        )
    }
}

@Composable
internal fun LinuxInstallation.label(): String =
    DEFAULT_LINUX_PROFILES.firstOrNull { it.id == distribution.profile }?.displayName
        ?: uiStrings().get(R.string.linux_custom_image)

@Composable
internal fun LinuxSelector(
    state: LinuxEnvironmentState,
    enabled: Boolean,
    onSelect: (LinuxInstallation) -> Unit,
    onRemove: () -> Unit,
) {
    val strings = uiStrings()
    SettingsSectionTitle(strings.get(R.string.linux_terminal_selection))
    SettingsCard {
        SettingsRadioGroup {
            state.installations.forEachIndexed { index, item ->
                if (index > 0) SettingsCardDivider()
                SettingsRadioRow(
                    label = item.label(),
                    selected = item == state.active,
                    enabled = enabled,
                    onClick = { if (item != state.active) onSelect(item) },
                )
            }
        }
        state.active?.let { current ->
            ThetaTextButton(enabled = enabled, onClick = onRemove) {
                Text(strings.get(R.string.linux_remove_named, current.label()), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
internal fun LinuxFileBrowser(manager: LinuxEnvironmentManager, state: LinuxEnvironmentState) {
    if (state.installations.isEmpty()) return
    var selected by remember(state.installations, state.selected) {
        mutableStateOf(state.active ?: state.installations.first())
    }
    if (state.installations.size > 1) {
        SettingsSectionTitle(uiStrings().get(R.string.linux_browse_selection))
        SettingsFilterBar(state.installations, selected, { it.label() }) { selected = it }
    }
    SettingsTabBody(selected) {
        key(selected) { LinuxDirectoryView(manager, selected) }
    }
}

@Composable
private fun LinuxDirectoryView(manager: LinuxEnvironmentManager, installation: LinuxInstallation) {
    val strings = uiStrings()
    val name = installation.label()
    var path by remember { mutableStateOf(emptyList<String>()) }
    var page by remember(path) { mutableStateOf(0) }
    var reload by remember { mutableStateOf(0) }
    var release by remember { mutableStateOf(false) }
    var data by remember(path, page, reload) { mutableStateOf<LinuxFilePage?>(null) }
    var failure by remember(path, page, reload) { mutableStateOf<Int?>(null) }

    LaunchedEffect(path, page, reload) {
        try {
            if (release) {
                release = false
                manager.releaseMounts(installation)
            }
            data = manager.browse(path, page, installation)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: LinuxMountsActive) {
            failure = R.string.linux_mounted
        } catch (_: Exception) {
            failure = R.string.linux_read_error
        }
    }
    SettingsSectionTitle(strings.get(R.string.linux_files, name))
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(strings.get(R.string.linux_files_hint), style = MaterialTheme.typography.bodySmall)
            ThetaActionGroup {
                if (path.isNotEmpty()) ThetaTextButton(onClick = { path = path.dropLast(1) }) {
                    Text(strings.get(R.string.linux_up))
                }
                ThetaTextButton(onClick = { reload++ }) { Text(strings.get(R.string.linux_refresh)) }
                if (page > 0) ThetaTextButton(onClick = { page-- }) { Text(strings.get(R.string.linux_previous)) }
                if (data?.more == true) ThetaTextButton(onClick = { page++ }) { Text(strings.get(R.string.linux_next)) }
            }
            if (failure == null && data == null) ThetaLinearProgress(Modifier.fillMaxWidth())
            failure?.let {
                Text(strings.get(it), color = MaterialTheme.colorScheme.error)
                if (it == R.string.linux_mounted) ThetaSecondaryButton(onClick = { release = true; reload++ }) {
                    Text(strings.get(R.string.linux_unmount))
                }
            }
            data?.let { result ->
                Text(result.pathLabel, color = MaterialTheme.colorScheme.primary)
                val content = result.text
                if (content != null) {
                    SettingsCodeBlock(content.ifEmpty { strings.get(R.string.linux_empty_text) })
                } else {
                    if (result.entries.isEmpty()) Text(strings.get(R.string.linux_empty_dir))
                    result.entries.forEach { item ->
                        ThetaTextButton(onClick = { path = path + item.name }) {
                            Text(if (item.directory) strings.get(R.string.linux_folder, item.name)
                                else strings.get(R.string.linux_file, item.name, item.size))
                        }
                    }
                }
            }
        }
    }
}
