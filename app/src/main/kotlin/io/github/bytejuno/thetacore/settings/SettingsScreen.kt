package io.github.bytejuno.thetacore.settings

import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.ui.theme.ThemeMode
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.LocalThemePreferenceState
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.*

@Composable
internal fun SettingsScreen(host: ThetaApplication, destination: SettingsDestination,
    navigate: (SettingsDestination) -> Unit, back: () -> Unit, personaEnabled: Boolean, onPlugins: (() -> Unit)? = null) {
    val strings = uiStrings()
    when (destination) {
        SettingsDestination.HOME -> {
            val approval by host.approvalSettings.state.collectAsState()
            LaunchedEffect(host) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { host.approvalSettings.ensureLoaded() } }
            val theme = LocalThemePreferenceState.current
            SettingsHome(
                navigate = navigate,
                back = back,
                approval = approval.mode.takeUnless { approval.rulesUnavailable },
                mode = theme.preference.mode.takeUnless { theme.loading || theme.failed },
                uiStyle = theme.preference.uiStyle.takeUnless { theme.loading || theme.failed },
                summaries = settingsSummaries(host),
            )
        }
        SettingsDestination.PROVIDERS -> ProviderScreen(host, back)
        SettingsDestination.SAFETY -> ChatApprovalDialog(host, back) { navigate(SettingsDestination.TOOLS) }
        SettingsDestination.TOOLS -> ToolApprovalDialog(host, back)
        SettingsDestination.MEMORY -> io.github.bytejuno.thetacore.memory.MemoryScreen(host, back)
        SettingsDestination.AUTOMATION -> io.github.bytejuno.thetacore.automation.AutomationScreen(
            host = host,
            back = back,
            onOpenApproval = { navigate(SettingsDestination.SAFETY) },
        )
        SettingsDestination.MCP -> io.github.bytejuno.thetacore.mcp.McpScreen(host, back)
        SettingsDestination.PERSONAS -> PersonaSettingsScreen(host, personaEnabled, back, onPlugins)
        SettingsDestination.APPEARANCE -> AppearanceSettingsScreen(back)
        SettingsDestination.VOICE -> io.github.bytejuno.thetacore.voice.VoiceSettings(back)
        SettingsDestination.LANGUAGE -> SettingsPage(strings.get(R.string.language_title), back) { AppLanguageSetting(showTitle = false) }
        SettingsDestination.BACKGROUND -> SettingsPage(strings.get(R.string.background_title), back) { BackgroundDiagnostics() }
        SettingsDestination.FLOATING_PROGRESS -> io.github.bytejuno.thetacore.overlay.FloatingProgressSettings(host, back)
        SettingsDestination.WEB_SEARCH -> io.github.bytejuno.thetacore.web.WebSearchSettingsScreen(back)
        SettingsDestination.DEVICE_PERMISSIONS -> DevicePermissionsScreen(back)
        SettingsDestination.HOST_CAPABILITIES -> HostCapabilitiesScreen(host, back)
        SettingsDestination.REMOTE_CONTROL -> RemoteControlSettingsScreen(host, back)
        SettingsDestination.BACKUP -> io.github.bytejuno.thetacore.backup.BackupSettingsScreen(back)
        SettingsDestination.ABOUT -> AboutThetaScreen(back)
        SettingsDestination.CHAT -> Unit
    }
}

@Composable
internal fun SettingsHome(navigate: (SettingsDestination) -> Unit, back: () -> Unit, approval: ApprovalMode? = null, mode: ThemeMode? = null,
    summaries: Map<SettingsDestination, String> = emptyMap(), uiStyle: UiStyle? = null) {
    SettingsPage(uiStrings().get(R.string.chat_settings), back) {
        SettingsGroup(R.string.settings_models_agent, listOf(
            SettingsEntry(R.string.providers_title, SettingsDestination.PROVIDERS, R.drawable.ic_settings_models),
            SettingsEntry(R.string.settings_personas_skills, SettingsDestination.PERSONAS, R.drawable.ic_settings_persona),
            SettingsEntry(R.string.memory_title, SettingsDestination.MEMORY, R.drawable.ic_settings_memory),
            SettingsEntry(R.string.web_title, SettingsDestination.WEB_SEARCH, R.drawable.ic_settings_web),
            SettingsEntry(R.string.automation_title, SettingsDestination.AUTOMATION, R.drawable.ic_settings_automation),
            SettingsEntry(R.string.mcp_title, SettingsDestination.MCP, R.drawable.ic_settings_mcp)), navigate, summaries)
        SettingsGroup(R.string.settings_safety, listOf(SettingsEntry(R.string.chat_approval_settings, SettingsDestination.SAFETY, R.drawable.ic_settings_safety)), navigate, summaries, approval)
        SettingsGroup(R.string.settings_preferences_group, listOf(
            SettingsEntry(R.string.settings_appearance, SettingsDestination.APPEARANCE, R.drawable.ic_settings_appearance),
            SettingsEntry(R.string.language_title, SettingsDestination.LANGUAGE, R.drawable.ic_settings_language),
            SettingsEntry(R.string.voice_title, SettingsDestination.VOICE, R.drawable.ic_voice_mic)), navigate, summaries, mode = mode, uiStyle = uiStyle)
        SettingsGroup(R.string.settings_device_group, listOf(
            SettingsEntry(R.string.backup_title, SettingsDestination.BACKUP, R.drawable.ic_settings_backup),
            SettingsEntry(R.string.device_permissions_title, SettingsDestination.DEVICE_PERMISSIONS, R.drawable.ic_settings_device),
            SettingsEntry(R.string.host_cap_title, SettingsDestination.HOST_CAPABILITIES, R.drawable.ic_settings_workspace),
            SettingsEntry(R.string.remote_ctrl_title, SettingsDestination.REMOTE_CONTROL, R.drawable.ic_settings_remote),
            SettingsEntry(R.string.floating_progress_title, SettingsDestination.FLOATING_PROGRESS, R.drawable.ic_settings_overlay),
            SettingsEntry(R.string.background_title, SettingsDestination.BACKGROUND, R.drawable.ic_settings_background)), navigate, summaries)
        SettingsGroup(R.string.theta_about_section, listOf(
            SettingsEntry(R.string.theta_about, SettingsDestination.ABOUT, R.drawable.ic_chat_task)), navigate, summaries)
    }
}

private data class SettingsEntry(val label: Int, val destination: SettingsDestination, val icon: Int)

@Composable
private fun SettingsGroup(title: Int, entries: List<SettingsEntry>, navigate: (SettingsDestination) -> Unit,
    summaries: Map<SettingsDestination, String>, approval: ApprovalMode? = null, mode: ThemeMode? = null, uiStyle: UiStyle? = null) {
    val strings = uiStrings()
    SettingsSectionTitle(strings.get(title))
    SettingsItemGroup(entries.size) { index ->
        val (label, destination, icon) = entries[index]
        val resolvedSummary = when (destination) {
            SettingsDestination.ABOUT -> thetaBuildSummary(strings)
            SettingsDestination.APPEARANCE -> {
                val modeLabel = when (mode) {
                    null -> null
                    ThemeMode.SYSTEM -> strings.get(R.string.settings_theme_system)
                    ThemeMode.LIGHT -> strings.get(R.string.settings_theme_light)
                    ThemeMode.DARK -> strings.get(R.string.settings_theme_dark)
                }
                val styleLabel = when (uiStyle) {
                    null -> null
                    UiStyle.MATERIAL3 -> strings.get(R.string.settings_style_material_short)
                    UiStyle.HYPER -> strings.get(R.string.settings_style_hyper_short)
                }
                when {
                    styleLabel != null && modeLabel != null -> strings.get(R.string.settings_appearance_summary, styleLabel, modeLabel)
                    modeLabel != null -> modeLabel
                    else -> null
                }
            }
            SettingsDestination.SAFETY -> when (approval) {
                ApprovalMode.BALANCED -> strings.get(R.string.settings_balanced_label)
                ApprovalMode.FULL_AUTO -> strings.get(R.string.chat_approval_mode_full_auto)
                null -> null
                else -> strings.get(R.string.chat_approval_mode_strict)
            }
            else -> null
        }
        SettingsLink(
            title = strings.get(label),
            summary = (resolvedSummary ?: summaries[destination])?.takeIf { it.isNotBlank() },
            icon = icon,
            onClick = { navigate(destination) },
        )
    }
}
