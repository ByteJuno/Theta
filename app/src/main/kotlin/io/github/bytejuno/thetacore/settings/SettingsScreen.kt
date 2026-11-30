package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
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
                theme.preference.mode.takeUnless { theme.loading || theme.failed })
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
        SettingsDestination.LANGUAGE -> SettingsPage(strings.get(R.string.language_title), back) { AppLanguageSetting() }
        SettingsDestination.BACKGROUND -> SettingsPage(strings.get(R.string.background_title), back) { BackgroundDiagnostics() }
        SettingsDestination.FLOATING_PROGRESS -> io.github.bytejuno.thetacore.overlay.FloatingProgressSettings(host, back)
        SettingsDestination.WEB_SEARCH -> io.github.bytejuno.thetacore.web.WebSearchSettingsScreen(back)
        SettingsDestination.DEVICE_PERMISSIONS -> DevicePermissionsScreen(back)
        SettingsDestination.CHAT -> Unit
    }
}

@Composable
internal fun SettingsHome(navigate: (SettingsDestination) -> Unit, back: () -> Unit, approval: ApprovalMode? = null, mode: ThemeMode? = null) {
    SettingsPage(uiStrings().get(R.string.chat_settings), back) {
        SettingsGroup(R.string.settings_models_agent, listOf(
            R.string.providers_title to SettingsDestination.PROVIDERS,
            R.string.settings_personas_skills to SettingsDestination.PERSONAS,
            R.string.memory_title to SettingsDestination.MEMORY,
            R.string.web_title to SettingsDestination.WEB_SEARCH,
            R.string.automation_title to SettingsDestination.AUTOMATION,
            R.string.mcp_title to SettingsDestination.MCP), navigate)
        SettingsGroup(R.string.settings_safety, listOf(R.string.chat_approval_settings to SettingsDestination.SAFETY), navigate, approval)
        SettingsGroup(R.string.settings_customization, listOf(R.string.settings_appearance to SettingsDestination.APPEARANCE), navigate, mode = mode)
        SettingsGroup(R.string.settings_system, listOf(
            R.string.device_permissions_title to SettingsDestination.DEVICE_PERMISSIONS,
            R.string.language_title to SettingsDestination.LANGUAGE,
            R.string.voice_title to SettingsDestination.VOICE,
            R.string.floating_progress_title to SettingsDestination.FLOATING_PROGRESS,
            R.string.background_title to SettingsDestination.BACKGROUND), navigate)
    }
}

@Composable
private fun SettingsGroup(title: Int, entries: List<Pair<Int, SettingsDestination>>, navigate: (SettingsDestination) -> Unit,
    approval: ApprovalMode? = null, mode: ThemeMode? = null) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    Text(strings.get(title), modifier = Modifier.padding(top = tokens.smallGap), style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary)
    Column {
        entries.forEachIndexed { index, (label, destination) ->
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
            Row(Modifier.fillMaxWidth().clickable { navigate(destination) }.heightIn(min = 52.dp)
                .padding(vertical = tokens.smallGap), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(strings.get(label), style = MaterialTheme.typography.bodyLarge)
                    summary?.let { Text(strings.get(it), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                Icon(painterResource(R.drawable.ic_settings_back), null, Modifier.size(18.dp).rotate(180f),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (index < entries.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}
