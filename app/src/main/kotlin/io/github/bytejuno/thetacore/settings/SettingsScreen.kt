package io.github.bytejuno.thetacore.settings

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThemeMode
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.LocalThemePreferenceState
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.*

@Composable
internal fun SettingsScreen(host: ThetaApplication, destination: SettingsDestination,
    navigate: (SettingsDestination) -> Unit, back: () -> Unit, personaEnabled: Boolean, onPlugins: (() -> Unit)? = null,
    galleryActions: GalleryActions? = null, projectDirectory: String? = null,
    search: MutableState<String> = rememberSaveable { mutableStateOf(String()) }, onCharacterStarted: () -> Unit = back) {
    val strings = uiStrings()
    when (destination) {
        SettingsDestination.HOME -> {
            val theme = LocalThemePreferenceState.current
            SettingsHome(
                navigate = navigate,
                back = back,
                mode = theme.preference.mode.takeUnless { theme.loading || theme.failed },
                uiStyle = theme.preference.uiStyle.takeUnless { theme.loading || theme.failed },
                summaries = settingsSummaries(host),
                search = search,
            )
        }
        SettingsDestination.PROVIDERS -> ProviderScreen(host, back)
        SettingsDestination.CHAT_TITLES -> ChatTitleSettingsScreen(host, back) { navigate(SettingsDestination.PROVIDERS) }
        SettingsDestination.SUBAGENTS -> io.github.bytejuno.thetacore.subagent.SubagentSettingsScreen(host, back) {
            navigate(SettingsDestination.PROVIDERS)
        }
        SettingsDestination.SAFETY -> ChatApprovalDialog(host, back) { navigate(SettingsDestination.TOOLS) }
        SettingsDestination.TOOLS -> ToolApprovalDialog(host, back)
        SettingsDestination.MEMORY -> io.github.bytejuno.thetacore.memory.MemoryScreen(host, back)
        SettingsDestination.AUTOMATION -> io.github.bytejuno.thetacore.automation.AutomationScreen(
            host = host,
            back = back,
        )
        SettingsDestination.MCP -> io.github.bytejuno.thetacore.mcp.McpScreen(host, back)
        SettingsDestination.CHARACTERS -> CharacterLibraryScreen(remember(host) { CharacterLibraryActions(host.chat) }, back, onCharacterStarted)
        SettingsDestination.PERSONAS -> PersonaSettingsScreen(host, personaEnabled, back, onPlugins)
        SettingsDestination.APPEARANCE -> AppearanceSettingsScreen(back)
        SettingsDestination.VOICE -> io.github.bytejuno.thetacore.voice.VoiceSettings(back)
        SettingsDestination.LANGUAGE -> SettingsPage(strings.get(R.string.language_title), back) { AppLanguageSetting(showTitle = false) }
        SettingsDestination.BACKGROUND -> SettingsPage(strings.get(R.string.background_title), back) { BackgroundDiagnostics() }
        SettingsDestination.FLOATING_PROGRESS -> io.github.bytejuno.thetacore.overlay.FloatingProgressSettings(host, back) {
            navigate(SettingsDestination.PROVIDERS)
        }
        SettingsDestination.WEB_SEARCH -> io.github.bytejuno.thetacore.web.WebSearchSettingsScreen(back)
        SettingsDestination.DEVICE_PERMISSIONS -> DevicePermissionsScreen(back, initialSection = deviceSectionFor(search.value))
        SettingsDestination.HOST_CAPABILITIES -> HostCapabilitiesScreen(host, back)
        SettingsDestination.WORKSPACE -> io.github.bytejuno.thetacore.workspace.WorkspaceScreen(
            io.github.bytejuno.thetacore.workspace.WorkspaceManager.get(host), back,
            projectDirectory = projectDirectory,
            settings = { navigate(SettingsDestination.HOST_CAPABILITIES) },
            terminal = { navigate(SettingsDestination.TERMINAL) },
        )
        SettingsDestination.TERMINAL -> io.github.bytejuno.thetacore.terminal.TerminalScreen(
            io.github.bytejuno.thetacore.terminal.TerminalRuntime.get(host).executor, back,
            projectDirectory = projectDirectory,
            settings = { navigate(SettingsDestination.HOST_CAPABILITIES) },
        )
        SettingsDestination.GALLERY -> GeneratedImageGalleryScreen(remember(host) { GeneratedImages(host::hostTools) },
            back, galleryActions, configure = { navigate(SettingsDestination.IMAGE_GENERATION) })
        SettingsDestination.IMAGE_GENERATION -> ImageGenerationSettingsScreen(host, back) {
            navigate(SettingsDestination.PROVIDERS)
        }
        SettingsDestination.REMOTE_CONTROL -> RemoteControlSettingsScreen(host, back)
        SettingsDestination.BACKUP -> io.github.bytejuno.thetacore.backup.BackupSettingsScreen(back)
        SettingsDestination.ABOUT -> AboutThetaScreen(back)
        SettingsDestination.CHAT -> Unit
    }
}

@Composable
internal fun SettingsHome(navigate: (SettingsDestination) -> Unit, back: () -> Unit, mode: ThemeMode? = null,
    summaries: Map<SettingsDestination, String> = emptyMap(), uiStyle: UiStyle? = null,
    search: MutableState<String> = rememberSaveable { mutableStateOf(String()) }) {
    val strings = uiStrings()
    val focus = LocalFocusManager.current
    var query by search
    val sections = remember(query, strings) { filterSettings(query) { strings.get(it) } }
    val section = remember(query) { deviceSectionFor(query) }
    val results = if (section == DeviceSection.ALL || section == DeviceSection.OPTIONAL) summaries
        else summaries + (SettingsDestination.DEVICE_PERMISSIONS to strings.get(section.label))
    SettingsPage(strings.get(R.string.chat_settings), back) {
        ThetaTextField(
            value = query, onValueChange = { query = it.take(100) },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text(strings.get(R.string.hub_search)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(20.dp)) },
            trailingIcon = if (query.isNotEmpty()) { {
                IconButton(onClick = { query = String(); focus.clearFocus() }) {
                    Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear), Modifier.size(18.dp))
                }
            } } else null,
        )
        if (sections.isEmpty()) SettingsHintText(strings.get(R.string.hub_empty))
        sections.forEach { section ->
            key(section.title) {
                SettingsGroup(section.title, section.entries, { destination ->
                    focus.clearFocus()
                    navigate(destination)
                }, results, mode, uiStyle)
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: Int, entries: List<SettingsEntry>, navigate: (SettingsDestination) -> Unit,
    summaries: Map<SettingsDestination, String>, mode: ThemeMode? = null, uiStyle: UiStyle? = null) {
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
