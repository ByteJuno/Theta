package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.ui.theme.ThemeMode
import io.github.bytejuno.thetacore.ui.theme.LocalThemePreferenceState
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens

@Composable
internal fun SettingsScreen(host: ThetaApplication, destination: SettingsDestination,
    navigate: (SettingsDestination) -> Unit, back: () -> Unit, personaEnabled: Boolean) {
    val strings = uiStrings()
    when (destination) {
        SettingsDestination.HOME -> {
            val approval by host.approvalSettings.state.collectAsState()
            LaunchedEffect(host) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { host.approvalSettings.ensureLoaded() } }
            val theme = LocalThemePreferenceState.current
            SettingsHome(navigate, back, approval.mode.takeUnless { approval.rulesUnavailable },
                theme.preference.mode.takeUnless { theme.loading || theme.failed }, settingsSummaries(host))
        }
        SettingsDestination.PROVIDERS -> ProviderScreen(host, back)
        SettingsDestination.SAFETY -> ChatApprovalDialog(host, back) { navigate(SettingsDestination.TOOLS) }
        SettingsDestination.TOOLS -> ToolApprovalDialog(host, back)
        SettingsDestination.MEMORY -> io.github.bytejuno.thetacore.memory.MemoryScreen(host, back)
        SettingsDestination.AUTOMATION -> io.github.bytejuno.thetacore.automation.AutomationScreen(host, back)
        SettingsDestination.MCP -> io.github.bytejuno.thetacore.mcp.McpScreen(host, back)
        SettingsDestination.PERSONAS -> PersonaSettingsScreen(host, personaEnabled, back)
        SettingsDestination.APPEARANCE -> AppearanceSettingsScreen(back)
        SettingsDestination.VOICE -> io.github.bytejuno.thetacore.voice.VoiceSettings(back)
        SettingsDestination.LANGUAGE -> SettingsPage(strings.get(R.string.language_title), back) { AppLanguageSetting(showTitle = false) }
        SettingsDestination.BACKGROUND -> SettingsPage(strings.get(R.string.background_title), back) { BackgroundDiagnostics() }
        SettingsDestination.FLOATING_PROGRESS -> io.github.bytejuno.thetacore.overlay.FloatingProgressSettings(host, back)
        SettingsDestination.WEB_SEARCH -> io.github.bytejuno.thetacore.web.WebSearchSettingsScreen(back)
        SettingsDestination.DEVICE_PERMISSIONS -> DevicePermissionsScreen(back)
        SettingsDestination.CHAT -> Unit
    }
}

@Composable
internal fun SettingsHome(navigate: (SettingsDestination) -> Unit, back: () -> Unit, approval: ApprovalMode? = null, mode: ThemeMode? = null,
    summaries: Map<SettingsDestination, String> = emptyMap()) {
    SettingsPage(uiStrings().get(R.string.chat_settings), back) {
        SettingsGroup(R.string.settings_models_agent, listOf(
            SettingsEntry(R.string.providers_title, SettingsDestination.PROVIDERS, R.drawable.ic_settings_models),
            SettingsEntry(R.string.settings_personas_skills, SettingsDestination.PERSONAS, R.drawable.ic_settings_persona),
            SettingsEntry(R.string.memory_title, SettingsDestination.MEMORY, R.drawable.ic_settings_memory),
            SettingsEntry(R.string.web_title, SettingsDestination.WEB_SEARCH, R.drawable.ic_settings_web),
            SettingsEntry(R.string.automation_title, SettingsDestination.AUTOMATION, R.drawable.ic_settings_automation),
            SettingsEntry(R.string.mcp_title, SettingsDestination.MCP, R.drawable.ic_settings_mcp)), navigate, summaries)
        SettingsGroup(R.string.settings_safety, listOf(SettingsEntry(R.string.chat_approval_settings, SettingsDestination.SAFETY, R.drawable.ic_settings_safety)), navigate, summaries, approval)
        SettingsGroup(R.string.settings_customization, listOf(SettingsEntry(R.string.settings_appearance, SettingsDestination.APPEARANCE, R.drawable.ic_settings_appearance)), navigate, summaries, mode = mode)
        SettingsGroup(R.string.settings_system, listOf(
            SettingsEntry(R.string.device_permissions_title, SettingsDestination.DEVICE_PERMISSIONS, R.drawable.ic_settings_device),
            SettingsEntry(R.string.language_title, SettingsDestination.LANGUAGE, R.drawable.ic_settings_language),
            SettingsEntry(R.string.voice_title, SettingsDestination.VOICE, R.drawable.ic_voice_mic),
            SettingsEntry(R.string.floating_progress_title, SettingsDestination.FLOATING_PROGRESS, R.drawable.ic_settings_overlay),
            SettingsEntry(R.string.background_title, SettingsDestination.BACKGROUND, R.drawable.ic_settings_background)), navigate, summaries)
    }
}

private data class SettingsEntry(val label: Int, val destination: SettingsDestination, val icon: Int)

@Composable
private fun SettingsGroup(title: Int, entries: List<SettingsEntry>, navigate: (SettingsDestination) -> Unit,
    summaries: Map<SettingsDestination, String>, approval: ApprovalMode? = null, mode: ThemeMode? = null) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    Text(strings.get(title), modifier = Modifier.padding(start = 6.dp, top = 4.dp), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    SettingsCard {
        entries.forEachIndexed { index, (label, destination, icon) ->
            val summary = when (destination) {
                SettingsDestination.APPEARANCE -> when (mode) {
                    null -> null
                    ThemeMode.SYSTEM -> R.string.settings_theme_system
                    ThemeMode.LIGHT -> R.string.settings_theme_light
                    ThemeMode.DARK -> R.string.settings_theme_dark
                }
                SettingsDestination.SAFETY -> when (approval) {
                    ApprovalMode.BALANCED -> R.string.chat_approval_mode_balanced
                    ApprovalMode.FULL_AUTO -> R.string.chat_approval_mode_full_auto
                    null -> null
                    else -> R.string.chat_approval_mode_strict
                }
                else -> null
            }
            SettingsLink(strings.get(label), summary?.let { strings.get(it) } ?: summaries[destination], icon) { navigate(destination) }
            if (index < entries.lastIndex) HorizontalDivider(
                Modifier.padding(start = tokens.pageInset + 36.dp + 12.dp, end = tokens.pageInset),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        }
    }
}
