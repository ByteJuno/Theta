package io.github.bytejuno.thetacore.settings

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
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
import io.github.bytejuno.thetacore.uiStrings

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
    val charActions = remember(host) { CharacterLibraryActions(host.chat) }
    val characters = rememberCharacterLibraryState(charActions)
    var personas by rememberSaveable(initialPersonas) { mutableStateOf(initialPersonas) }
    val editor = characters.editing
    if (editor != null) {
        CharacterEditor(editor, charActions, back = { characters.setEditing(null) }) { saved ->
            characters.onSaved(editor, saved)
        }
        return
    }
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
    )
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
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val tabEnabled = if (personas) !personaState.busy else !characterState.busy
    ToolsPage(
        title = strings.get(R.string.identity_title),
        back = back,
        canGoBack = !(personas && personaState.busy),
        actions = {
            if (personas) {
                SettingsHeaderTextAction(
                    label = strings.get(R.string.settings_persona_refresh),
                    enabled = !personaState.busy,
                    onClick = onReloadPersonas,
                )
            } else {
                CharacterLibraryHeaderActions(characterState)
            }
        },
    ) {
        val sidePadding = LocalSettingsSidePadding.current
        Box(
            Modifier.fillMaxWidth().padding(
                start = sidePadding + tokens.pageInset,
                end = sidePadding + tokens.pageInset,
                top = 8.dp,
                bottom = 8.dp,
            ),
        ) {
            IdentityTabs(personas = personas, enabled = tabEnabled, switch = { onSelectTab(!personas) })
        }
        Crossfade(
            targetState = personas,
            animationSpec = tween(150),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { isPersonas ->
            if (isPersonas) {
                PersonaSettingsTabContent(
                    state = personaState,
                    enabled = personaEnabled,
                    onPlugins = onPlugins,
                    select = onSelectPersona,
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
    PersonaSettingsContent(persona.state, enabled, back, onPlugins, persona::load, persona::select, onCharacters)
}

@Composable
internal fun PersonaSettingsContent(state: ChatPersonaState,
    enabled: Boolean, back: () -> Unit, onPlugins: (() -> Unit)?, reload: () -> Unit,
    select: (String?) -> Unit, onCharacters: () -> Unit) {
    val strings = uiStrings()
    SettingsPage(
        strings.get(R.string.identity_title),
        back,
        canGoBack = !state.busy,
        headerAction = {
            SettingsHeaderTextAction(
                label = strings.get(R.string.settings_persona_refresh),
                enabled = !state.busy,
                onClick = reload,
            )
        },
    ) {
        IdentityTabs(true, !state.busy, onCharacters)
        PersonaSettingsBody(state, enabled, onPlugins, select)
    }
}

@Composable
internal fun PersonaSettingsTabContent(
    state: ChatPersonaState,
    enabled: Boolean,
    onPlugins: (() -> Unit)?,
    select: (String?) -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val sidePadding = LocalSettingsSidePadding.current
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = sidePadding + tokens.pageInset,
                end = sidePadding + tokens.pageInset,
                top = 10.dp,
                bottom = 10.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(tokens.contentGap),
    ) {
        PersonaSettingsBody(state, enabled, onPlugins, select)
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ColumnScope.PersonaSettingsBody(
    state: ChatPersonaState,
    enabled: Boolean,
    onPlugins: (() -> Unit)?,
    select: (String?) -> Unit,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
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
        SettingsEmptyStateCard(
            R.drawable.ic_settings_persona,
            strings.get(R.string.settings_personas_empty_title),
            strings.get(R.string.settings_personas_empty_hint),
            strings.get(R.string.settings_open_extensions),
            onAction = onPlugins,
        )
        return
    }
    SettingsSectionTitle(strings.get(R.string.chat_persona))
    SettingsCard {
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
