package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.AssistantPromptConfig
import io.github.bytejuno.thetacore.chat.AssistantPromptLimits
import io.github.bytejuno.thetacore.chat.CharacterEditor
import io.github.bytejuno.thetacore.chat.CharacterLibraryActions
import io.github.bytejuno.thetacore.chat.CharacterLibraryHeaderActions
import io.github.bytejuno.thetacore.chat.CharacterLibraryState
import io.github.bytejuno.thetacore.chat.CharacterLibraryTabContent
import io.github.bytejuno.thetacore.chat.ChatPersonaState
import io.github.bytejuno.thetacore.chat.rememberCharacterLibraryState
import io.github.bytejuno.thetacore.chat.rememberChatPersonaSelection
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSubpageTransition
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.ui.theme.ThetaTabContent
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun IdentityTabs(personas: Boolean, enabled: Boolean, switch: () -> Unit) {
    val strings = uiStrings()
    val selected = if (personas) 1 else 0
    io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs(
        listOf(strings.get(R.string.identity_characters), strings.get(R.string.identity_personas)),
        selected, { if (it != selected) switch() }, Modifier.fillMaxWidth(), enabled = enabled,
    )
}

@Composable
internal fun IdentitiesScreen(
    host: ThetaApplication,
    initialPersonas: Boolean,
    personaEnabled: Boolean,
    back: () -> Unit,
    onPlugins: (() -> Unit)?,
    onCharacterStarted: () -> Unit,
) {
    val persona = rememberChatPersonaSelection(host)
    val assistantConfig by host.assistantSettings.state.collectAsState()
    val scope = rememberCoroutineScope()
    var assistantBusy by remember { mutableStateOf(false) }
    var assistantSaved by remember { mutableStateOf(false) }
    var assistantError by remember { mutableStateOf(false) }
    val charActions = remember(host) { CharacterLibraryActions(host.chat) }
    val characters = rememberCharacterLibraryState(charActions)
    var personas by rememberSaveable(initialPersonas) { mutableStateOf(initialPersonas) }
    val editor = characters.editing
    var lastEditor by remember { mutableStateOf(editor) }
    SideEffect { if (editor != null) lastEditor = editor }
    ThetaSubpageTransition(
        targetState = editor != null,
        depthOf = { if (it) 1 else 0 },
    ) { isEditing ->
        if (isEditing) {
            val activeEditor = editor ?: lastEditor
            if (activeEditor != null) {
                CharacterEditor(activeEditor, charActions, back = { characters.setEditing(null) }) { saved ->
                    characters.onSaved(activeEditor, saved)
                }
            }
        } else {
            IdentitiesContent(
                personas = personas,
                onSelectTab = { personas = it },
                characterState = characters,
                characterActions = charActions,
                personaState = persona.state,
                personaEnabled = personaEnabled,
                onReloadPersonas = persona::load,
                onSelectPersona = persona::select,
                back = back,
                onPlugins = onPlugins,
                onCharacterStarted = onCharacterStarted,
                assistantConfig = assistantConfig,
                assistantBusy = assistantBusy,
                assistantSaved = assistantSaved,
                assistantError = assistantError,
                onToggleSmartRouting = { enabled ->
                    scope.launch {
                        assistantBusy = true; assistantError = false; assistantSaved = false
                        try { host.assistantSettings.setSmartRoutingEnabled(enabled) }
                        catch (c: CancellationException) { throw c }
                        catch (_: Exception) { assistantError = true }
                        finally { assistantBusy = false }
                    }
                },
                onSaveDefaultPrompt = { prompt ->
                    scope.launch {
                        assistantBusy = true; assistantError = false; assistantSaved = false
                        try {
                            host.assistantSettings.setDefaultSystemPrompt(prompt)
                            assistantSaved = true
                        } catch (c: CancellationException) { throw c }
                        catch (_: Exception) { assistantError = true }
                        finally { assistantBusy = false }
                    }
                },
            )
        }
    }
}

@Composable
internal fun IdentitiesContent(
    personas: Boolean,
    onSelectTab: (Boolean) -> Unit,
    characterState: CharacterLibraryState,
    characterActions: CharacterLibraryActions,
    personaState: ChatPersonaState,
    personaEnabled: Boolean,
    onReloadPersonas: () -> Unit,
    onSelectPersona: (String?) -> Unit,
    back: () -> Unit,
    onPlugins: (() -> Unit)?,
    onCharacterStarted: () -> Unit,
    assistantConfig: AssistantPromptConfig? = null,
    assistantBusy: Boolean = false,
    assistantSaved: Boolean = false,
    assistantError: Boolean = false,
    onToggleSmartRouting: ((Boolean) -> Unit)? = null,
    onSaveDefaultPrompt: ((String) -> Unit)? = null,
) {
    val strings = uiStrings()
    val tabEnabled = if (personas) !personaState.busy else !characterState.busy
    ToolsPage(
        title = strings.get(R.string.identity_title),
        back = back,
        canGoBack = !(personas && personaState.busy),
        actions = {
            if (personas) {
                SettingsRefreshAction(
                    label = strings.get(R.string.settings_persona_refresh),
                    enabled = !personaState.busy,
                    onClick = onReloadPersonas,
                )
            } else {
                CharacterLibraryHeaderActions(characterState)
            }
        },
    ) {
        val sidePadding = settingsContentInset()
        Box(
            Modifier.fillMaxWidth().padding(
                start = sidePadding,
                end = sidePadding,
                top = 8.dp,
                bottom = 8.dp,
            ),
        ) {
            IdentityTabs(personas = personas, enabled = tabEnabled, switch = { onSelectTab(!personas) })
        }
        ThetaTabContent(personas, Modifier.weight(1f).fillMaxWidth()) { isPersonas ->
            if (isPersonas) {
                PersonaSettingsTabContent(
                    state = personaState,
                    enabled = personaEnabled,
                    onPlugins = onPlugins,
                    select = onSelectPersona,
                    assistantConfig = assistantConfig,
                    assistantBusy = assistantBusy,
                    assistantSaved = assistantSaved,
                    assistantError = assistantError,
                    onToggleSmartRouting = onToggleSmartRouting,
                    onSaveDefaultPrompt = onSaveDefaultPrompt,
                )
            } else {
                CharacterLibraryTabContent(
                    state = characterState,
                    actions = characterActions,
                    onCharacterStarted = onCharacterStarted,
                )
            }
        }
    }
}

@Composable
internal fun PersonaSettingsScreen(host: ThetaApplication, enabled: Boolean, back: () -> Unit,
    onPlugins: (() -> Unit)?, onCharacters: () -> Unit) {
    val persona = rememberChatPersonaSelection(host)
    val assistantConfig by host.assistantSettings.state.collectAsState()
    val scope = rememberCoroutineScope()
    var assistantBusy by remember { mutableStateOf(false) }
    var assistantSaved by remember { mutableStateOf(false) }
    var assistantError by remember { mutableStateOf(false) }
    PersonaSettingsContent(
        state = persona.state,
        enabled = enabled,
        back = back,
        onPlugins = onPlugins,
        reload = persona::load,
        select = persona::select,
        onCharacters = onCharacters,
        assistantConfig = assistantConfig,
        assistantBusy = assistantBusy,
        assistantSaved = assistantSaved,
        assistantError = assistantError,
        onToggleSmartRouting = { smart ->
            scope.launch {
                assistantBusy = true; assistantError = false; assistantSaved = false
                try { host.assistantSettings.setSmartRoutingEnabled(smart) }
                catch (c: CancellationException) { throw c }
                catch (_: Exception) { assistantError = true }
                finally { assistantBusy = false }
            }
        },
        onSaveDefaultPrompt = { prompt ->
            scope.launch {
                assistantBusy = true; assistantError = false; assistantSaved = false
                try {
                    host.assistantSettings.setDefaultSystemPrompt(prompt)
                    assistantSaved = true
                } catch (c: CancellationException) { throw c }
                catch (_: Exception) { assistantError = true }
                finally { assistantBusy = false }
            }
        },
    )
}

@Composable
internal fun PersonaSettingsContent(state: ChatPersonaState,
    enabled: Boolean, back: () -> Unit, onPlugins: (() -> Unit)?, reload: () -> Unit,
    select: (String?) -> Unit, onCharacters: () -> Unit,
    assistantConfig: AssistantPromptConfig? = null,
    assistantBusy: Boolean = false,
    assistantSaved: Boolean = false,
    assistantError: Boolean = false,
    onToggleSmartRouting: ((Boolean) -> Unit)? = null,
    onSaveDefaultPrompt: ((String) -> Unit)? = null) {
    val strings = uiStrings()
    SettingsPage(
        strings.get(R.string.identity_title),
        back,
        canGoBack = !state.busy && !assistantBusy,
        headerAction = {
            SettingsRefreshAction(
                label = strings.get(R.string.settings_persona_refresh),
                enabled = !state.busy,
                onClick = reload,
            )
        },
    ) {
        IdentityTabs(true, !state.busy, onCharacters)
        PersonaSettingsBody(
            state = state,
            enabled = enabled,
            onPlugins = onPlugins,
            select = select,
            assistantConfig = assistantConfig,
            assistantBusy = assistantBusy,
            assistantSaved = assistantSaved,
            assistantError = assistantError,
            onToggleSmartRouting = onToggleSmartRouting,
            onSaveDefaultPrompt = onSaveDefaultPrompt,
        )
    }
}

@Composable
internal fun PersonaSettingsTabContent(
    state: ChatPersonaState,
    enabled: Boolean,
    onPlugins: (() -> Unit)?,
    select: (String?) -> Unit,
    assistantConfig: AssistantPromptConfig? = null,
    assistantBusy: Boolean = false,
    assistantSaved: Boolean = false,
    assistantError: Boolean = false,
    onToggleSmartRouting: ((Boolean) -> Unit)? = null,
    onSaveDefaultPrompt: ((String) -> Unit)? = null,
) {
    val tokens = LocalThetaThemeTokens.current
    val sidePadding = settingsContentInset()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = sidePadding,
                end = sidePadding,
                top = 10.dp,
                bottom = 10.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(tokens.contentGap),
    ) {
        PersonaSettingsBody(
            state = state,
            enabled = enabled,
            onPlugins = onPlugins,
            select = select,
            assistantConfig = assistantConfig,
            assistantBusy = assistantBusy,
            assistantSaved = assistantSaved,
            assistantError = assistantError,
            onToggleSmartRouting = onToggleSmartRouting,
            onSaveDefaultPrompt = onSaveDefaultPrompt,
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ColumnScope.PersonaSettingsBody(
    state: ChatPersonaState,
    enabled: Boolean,
    onPlugins: (() -> Unit)?,
    select: (String?) -> Unit,
    assistantConfig: AssistantPromptConfig? = null,
    assistantBusy: Boolean = false,
    assistantSaved: Boolean = false,
    assistantError: Boolean = false,
    onToggleSmartRouting: ((Boolean) -> Unit)? = null,
    onSaveDefaultPrompt: ((String) -> Unit)? = null,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme

    if (assistantConfig != null) {
        var promptDraft by remember(assistantConfig.defaultSystemPrompt) {
            mutableStateOf(assistantConfig.defaultSystemPrompt)
        }
        val dirty = promptDraft.trim() != assistantConfig.defaultSystemPrompt.trim()
        val overLimit = promptDraft.length > AssistantPromptLimits.MAX_DEFAULT_PROMPT_CHARS
        SettingsSectionTitle(strings.get(R.string.assistant_settings_section))
        SettingsCard {
            Column(
                Modifier.fillMaxWidth().padding(tokens.pageInset),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            strings.get(R.string.assistant_smart_routing_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            strings.get(R.string.assistant_smart_routing_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    ThetaSwitch(
                        checked = assistantConfig.smartRoutingEnabled,
                        enabled = !assistantBusy && onToggleSmartRouting != null,
                        onCheckedChange = { onToggleSmartRouting?.invoke(it) },
                    )
                }
                SettingsCardDivider(insetStart = 0.dp)
                ThetaTextField(
                    value = promptDraft,
                    onValueChange = { next ->
                        if (next.length <= AssistantPromptLimits.MAX_DEFAULT_PROMPT_CHARS) promptDraft = next
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !assistantBusy && onSaveDefaultPrompt != null,
                    minLines = 4,
                    maxLines = 10,
                    isError = overLimit,
                    label = { Text(strings.get(R.string.assistant_default_prompt_label)) },
                    placeholder = { Text(strings.get(R.string.assistant_default_prompt_placeholder)) },
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        strings.get(
                            R.string.assistant_default_prompt_count,
                            promptDraft.length,
                            AssistantPromptLimits.MAX_DEFAULT_PROMPT_CHARS,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (overLimit) colors.error else colors.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (promptDraft.isNotEmpty() || assistantConfig.defaultSystemPrompt.isNotEmpty()) {
                            ThetaTextButton(
                                enabled = !assistantBusy && onSaveDefaultPrompt != null,
                                onClick = {
                                    promptDraft = String()
                                    onSaveDefaultPrompt?.invoke(String())
                                },
                            ) { Text(strings.get(R.string.assistant_default_prompt_clear)) }
                        }
                        ThetaPrimaryButton(
                            enabled = !assistantBusy && dirty && !overLimit && onSaveDefaultPrompt != null,
                            onClick = { onSaveDefaultPrompt?.invoke(promptDraft) },
                        ) { Text(strings.get(R.string.assistant_default_prompt_save)) }
                    }
                }
                if (assistantSaved && !dirty) {
                    Text(
                        strings.get(R.string.assistant_default_prompt_saved),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.primary,
                    )
                }
                if (assistantError) {
                    Text(
                        strings.get(R.string.assistant_default_prompt_save_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                    )
                }
            }
        }
    }

    if (state.busy) ThetaLinearProgress(Modifier.fillMaxWidth())
    val isEmptyState = !state.busy && !state.error &&
        state.personas.isEmpty() && state.selection.id == null && !state.selection.unavailable
    if (!enabled && !isEmptyState) {
        SettingsHintText(strings.get(R.string.settings_persona_busy))
    }
    if (state.error) {
        SettingsCard {
            Text(
                strings.get(R.string.chat_persona_failed),
                Modifier.fillMaxWidth().padding(tokens.pageInset),
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
            )
        }
    }
    if (state.selection.unavailable) {
        SettingsHintText(strings.get(R.string.chat_persona_unavailable))
    }
    if (state.selection.recovered) {
        SettingsHintText(strings.get(R.string.chat_persona_recovered))
    }
    if (isEmptyState) {
        if (assistantConfig != null) {
            SettingsSectionTitle(strings.get(R.string.assistant_persona_packages_section))
            SettingsCard {
                Column(
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        strings.get(R.string.assistant_persona_packages_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    if (onPlugins != null) {
                        ThetaTextButton(onClick = onPlugins) {
                            Text(strings.get(R.string.settings_open_extensions))
                        }
                    }
                }
            }
        } else {
            SettingsEmptyStateCard(
                R.drawable.ic_settings_persona,
                strings.get(R.string.settings_personas_empty_title),
                strings.get(R.string.settings_personas_empty_hint),
                strings.get(R.string.settings_open_extensions),
                onAction = onPlugins,
            )
        }
        return
    }
    SettingsSectionTitle(
        strings.get(
            if (assistantConfig != null) R.string.assistant_persona_packages_section else R.string.chat_persona,
        ),
    )
    SettingsCard {
        SettingsRadioGroup {
            SettingsRadioRow(
                label = strings.get(R.string.chat_persona_none),
                selected = state.selection.id == null,
                enabled = enabled && !state.busy,
                onClick = { select(null) },
            )
            state.personas.forEach { item ->
                SettingsCardDivider()
                SettingsRadioRow(
                    label = item.name,
                    subtitle = item.systemPrompt.lineSequence().firstOrNull { it.isNotBlank() }
                        ?.take(160) ?: strings.get(R.string.chat_persona_next_run),
                    selected = state.selection.id == item.id,
                    enabled = enabled && !state.busy,
                    onClick = { select(item.id) },
                )
            }
        }
        if (!state.busy && state.personas.isEmpty()) {
            SettingsCardDivider()
            Text(
                strings.get(R.string.chat_persona_empty),
                Modifier.fillMaxWidth().padding(tokens.pageInset),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
    SettingsHintText(strings.get(R.string.chat_persona_next_run))
}
