package io.github.bytejuno.thetacore.settings

import io.github.bytejuno.thetacore.ui.plugins.PluginIcon
import io.github.bytejuno.thetacore.ui.plugins.PluginIconSpec
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaMascot
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThemeMode
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.LocalThemePreferenceState
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.*

internal data class HostPluginSettingsItem(
    val pluginId: String,
    val pluginName: String,
    val page: io.github.bytejuno.thetacore.sdk.SettingsPage,
    val iconSpec: PluginIconSpec? = null,
) {
    val title: String get() = page.title
    val summary: String? get() = page.summary?.takeIf { it.isNotBlank() }
}

internal fun collectHostPluginSettingsPages(
    plugins: List<io.github.bytejuno.thetacore.plugin.ManagedPlugin>,
    inSafeMode: Boolean,
    marketIcons: Map<String, String> = emptyMap(),
): List<HostPluginSettingsItem> {
    if (inSafeMode) return emptyList()
    return plugins.flatMap { plugin ->
        plugin.pages
            .filter { page -> runCatching { page.showInHostSettings }.getOrDefault(false) }
            .mapNotNull { page ->
                runCatching {
                    HostPluginSettingsItem(
                        pluginId = plugin.manifest.id,
                        pluginName = plugin.manifest.name,
                        page = page,
                        iconSpec = PluginIconSpec.code(plugin, preview = marketIcons[plugin.manifest.id]),
                    )
                }.getOrNull()
            }
    }
}

internal fun filterHostPluginSettingsPages(
    items: List<HostPluginSettingsItem>,
    query: String,
): List<HostPluginSettingsItem> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return items
    return items.filter { item ->
        item.title.lowercase().contains(needle) ||
            item.pluginName.lowercase().contains(needle) ||
            item.pluginId.lowercase().contains(needle) ||
            item.summary?.lowercase()?.contains(needle) == true
    }
}

@Composable
internal fun SettingsScreen(host: ThetaApplication, destination: SettingsDestination,
    navigate: (SettingsDestination) -> Unit, back: () -> Unit, personaEnabled: Boolean, onPlugins: (() -> Unit)? = null,
    onPluginsAll: (() -> Unit)? = onPlugins,
    onOpenPluginPage: ((io.github.bytejuno.thetacore.sdk.SettingsPage) -> Unit)? = null,
    galleryActions: GalleryActions? = null, projectDirectory: String? = null, directTerminal: Boolean = false,
    search: MutableState<String> = rememberSaveable { mutableStateOf(String()) }, onCharacterStarted: () -> Unit = back) {
    val strings = uiStrings()
    when (destination) {
        SettingsDestination.HOME -> {
            val theme = LocalThemePreferenceState.current
            val inSafeMode = runCatching { host.crashRecovery.policy.skipCode || host.crashRecovery.policy.skipData }.getOrDefault(false)
            val activeMarket = host.plugins.peekMarket()
            var cachedIcons by remember(host) { mutableStateOf<Map<String, String>>(emptyMap()) }
            LaunchedEffect(activeMarket, host) {
                if (activeMarket != null) {
                    runCatching { activeMarket.hydrateCachedIndex() }
                } else {
                    cachedIcons = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        io.github.bytejuno.thetacore.plugin.market.loadCachedMarketIcons(host)
                    }
                }
            }
            val marketIcons = remember(activeMarket?.stats, cachedIcons) {
                val live = activeMarket?.stats.orEmpty().mapNotNull { (id, s) -> s.iconBase64?.let { id to it } }.toMap()
                if (live.isNotEmpty()) live else cachedIcons
            }
            val pluginPages = collectHostPluginSettingsPages(host.plugins.plugins, inSafeMode, marketIcons)
            SettingsHome(
                navigate = { dest ->
                    if (dest == SettingsDestination.PLUGINS && onPluginsAll != null) onPluginsAll()
                    else navigate(dest)
                },
                back = back,
                mode = theme.preference.mode.takeUnless { theme.loading || theme.failed },
                uiStyle = theme.preference.uiStyle.takeUnless { theme.loading || theme.failed },
                summaries = settingsSummaries(host),
                search = search,
                pluginPages = pluginPages,
                onOpenPluginPage = onOpenPluginPage,
            )
        }
        SettingsDestination.PROVIDERS -> ProviderScreen(host, back)
        SettingsDestination.USAGE -> io.github.bytejuno.thetacore.usage.UsageSettingsScreen(host, back)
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
        SettingsDestination.PLUGINS -> LaunchedEffect(Unit) {
            onPluginsAll?.invoke()
            back()
        }
        SettingsDestination.CHARACTERS, SettingsDestination.PERSONAS -> {
            IdentitiesScreen(
                host = host,
                initialPersonas = destination == SettingsDestination.PERSONAS,
                personaEnabled = personaEnabled,
                back = back,
                onPlugins = onPlugins,
                onCharacterStarted = onCharacterStarted,
            )
        }
        SettingsDestination.SKILLS -> SkillsSettingsScreen(host, back, onPlugins)
        SettingsDestination.APPEARANCE -> AppearanceSettingsScreen(back)
        SettingsDestination.VOICE -> io.github.bytejuno.thetacore.voice.VoiceSettings(back)
        SettingsDestination.LANGUAGE -> SettingsPage(strings.get(R.string.language_title), back) { AppLanguageSetting(showTitle = false) }
        SettingsDestination.BACKGROUND -> DevicePermissionsScreen(back, initialSection = DeviceSection.BACKGROUND)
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
            io.github.bytejuno.thetacore.terminal.TerminalRuntime.get(host).executor, back, directShell = directTerminal,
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
    search: MutableState<String> = rememberSaveable { mutableStateOf(String()) },
    pluginPages: List<HostPluginSettingsItem> = emptyList(),
    onOpenPluginPage: ((io.github.bytejuno.thetacore.sdk.SettingsPage) -> Unit)? = null) {
    val strings = uiStrings()
    val focus = LocalFocusManager.current
    var query by search
    val sections = remember(query, strings) { filterSettings(query) { strings.get(it) } }
    val matchingPluginPages = remember(query, pluginPages) { filterHostPluginSettingsPages(pluginPages, query) }
    val section = remember(query) { deviceSectionFor(query) }
    val results = if (section == DeviceSection.ALL || section == DeviceSection.OPTIONAL) summaries
        else summaries + (SettingsDestination.DEVICE_PERMISSIONS to strings.get(section.label))
    SettingsPage(strings.get(R.string.chat_settings), back) {
        ThetaSearchField(query, { query = it.take(100) }, strings.get(R.string.hub_search),
            onClear = { query = String(); focus.clearFocus() })
        if (sections.isEmpty() && matchingPluginPages.isEmpty()) {
            SettingsEmptyStateCard(
                R.drawable.ic_chat_search, strings.get(R.string.hub_empty), query,
                actionLabel = strings.get(R.string.chat_search_clear),
                onAction = { query = String(); focus.clearFocus() },
            )
        }
        sections.forEach { section ->
            val sectionIndex = hubSections.indexOfFirst { it.title == section.title }.coerceAtLeast(0)
            key(section.title) {
                SettingsGroup(sectionIndex, section.title, section.entries, { destination ->
                    focus.clearFocus()
                    navigate(destination)
                }, results, mode, uiStyle)
            }
        }
        if (matchingPluginPages.isNotEmpty() && onOpenPluginPage != null) {
            SettingsSectionTitle(strings.get(R.string.plugin_settings_section))
            SettingsItemGroup(matchingPluginPages.size) { index ->
                val item = matchingPluginPages[index]
                SettingsLink(
                    title = item.title,
                    summary = item.summary ?: strings.get(R.string.plugin_settings_entry_fallback, item.pluginName),
                    icon = R.drawable.ic_drawer_plugins,
                    leadingContent = if (item.iconSpec != null) {
                        { PluginIcon(item.iconSpec) }
                    } else null,
                    onClick = {
                        focus.clearFocus()
                        onOpenPluginPage(item.page)
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingsGroup(sectionIndex: Int, title: Int, entries: List<SettingsEntry>, navigate: (SettingsDestination) -> Unit,
    summaries: Map<SettingsDestination, String>, mode: ThemeMode? = null, uiStyle: UiStyle? = null) {
    val strings = uiStrings()
    val tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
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
            iconTint = tint,
            leadingContent = if (destination == SettingsDestination.ABOUT) {
                {
                    val modifier = if (LocalThetaThemeTokens.current.hyper) {
                        Modifier.size(24.dp)
                    } else Modifier.size(36.dp)
                    ThetaMascot(modifier)
                }
            } else null,
            onClick = { navigate(destination) },
        )
    }
}
