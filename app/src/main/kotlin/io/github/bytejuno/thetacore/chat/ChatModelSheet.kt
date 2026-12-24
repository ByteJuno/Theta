package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.DataPersona
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ChatModelSheet(snapshot: ChatUiSnapshot, actions: ChatUiActions, close: () -> Unit) {
    val state = snapshot.models
    val persona = snapshot.persona
    val character = snapshot.chat.character
    var story by rememberSaveable(snapshot.chat.sessionId) { mutableStateOf(false) }
    val strings = uiStrings()
    val busy = state.loading || state.saving || persona.busy
    val enabled = !busy && !snapshot.chat.active && !snapshot.chat.pending && !snapshot.chat.loading
    var requested by remember(snapshot.chat.sessionId) { mutableStateOf<ModelRef?>(null) }
    var choosingPersona by rememberSaveable(snapshot.chat.sessionId) { mutableStateOf(false) }
    var following by remember(snapshot.chat.sessionId) { mutableStateOf(false) }
    val catalog = snapshot.quickChoice?.let { choice ->
        state.catalog.copy(bindings = state.catalog.bindings.copy(activeChatModelRef = choice.model))
    } ?: state.catalog
    LaunchedEffect(requested, following, state, snapshot.quickChoice) {
        if (!state.saving && state.error == null && (requested != null || following) &&
            requested == catalog.bindings.activeChatModelRef) close()
    }
    if (story && character != null && actions.saveStory != null && snapshot.chat.sessionId != null) {
        CharacterStoryEditor(snapshot.chat.sessionId, character, actions.saveStory) { story = false }
        return
    }
    ProviderModelSheet(catalog, ModelPurpose.CHAT, enabled, busy, state.error, close,
        select = { ref ->
            following = false
            requested = ref
            actions.selectModel(requireNotNull(ref))
        }, manage = { close(); actions.providers() }, sessionWindow = snapshot.chat.contextWindowTokens,
        header = {
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(strings.get(if (snapshot.quickChoice == null) R.string.chat_session_model_title else R.string.quick_model_title),
                        Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    actions.characters?.let { open ->
                        ThetaTextButton(onClick = { close(); open() }, enabled = !busy) {
                            Text(strings.get(R.string.character_library), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    ThetaIconButton(onClick = { close(); actions.personas() }, enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_settings_persona), strings.get(R.string.settings_personas_skills),
                            Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                actions.followChatModel?.let { follow ->
                    io.github.bytejuno.thetacore.settings.SettingsRadioRow(strings.get(R.string.subagents_follow),
                        snapshot.quickChoice?.model == null, enabled, subtitle = strings.get(R.string.quick_model_hint)) {
                        requested = null
                        following = true
                        follow()
                    }
                }
                if (character != null && actions.saveStory != null) {
                    ThetaTextButton(onClick = { story = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(character.card.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(strings.get(R.string.character_story))
                    }
                } else if (persona.personas.isNotEmpty() || persona.error || persona.selection.unavailable || persona.selection.recovered) {
                    ChatPersonaChoices(persona, actions, enabled) { choosingPersona = true }
                }
            }
        },
        groupByProvider = true, horizontalContentPadding = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp)
    if (choosingPersona && character == null) {
        fun choose(id: String?) {
            choosingPersona = false
            actions.selectPersona(id)
        }
        ThetaDialog(title = strings.get(R.string.chat_persona), onDismissRequest = { choosingPersona = false },
            confirmLabel = strings.get(R.string.chat_close), onConfirm = { choosingPersona = false }, wide = true) {
            ChatChoiceDirectory(persona.personas, DataPersona::id, DataPersona::name,
                R.string.chat_persona_search, R.string.chat_persona_no_match, shortcuts = {
                    ChatChoiceRow(strings.get(R.string.chat_persona_none), persona.selection.id == null, enabled) { choose(null) }
                }) { item ->
                ChatChoiceRow(item.name, item.id == persona.selection.id, enabled) { choose(item.id) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatPersonaChoices(persona: ChatPersonaState, actions: ChatUiActions, enabled: Boolean, browse: () -> Unit) {
    val strings = uiStrings()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (persona.personas.size > 5) {
            ThetaTextButton(onClick = browse, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text(strings.get(R.string.chat_persona), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Text(persona.label ?: strings.get(R.string.chat_persona_none), Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(16.dp))
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ThetaFilterChip(persona.selection.id == null, { actions.selectPersona(null) }, strings.get(R.string.chat_persona_none), enabled = enabled)
                persona.personas.forEach { p ->
                    key(p.id) { ThetaFilterChip(persona.selection.id == p.id, { actions.selectPersona(p.id) }, p.name, enabled = enabled) }
                }
            }
        }
        if (persona.error) {
            Text(strings.get(R.string.chat_persona_failed), color = MaterialTheme.colorScheme.error)
            ThetaTextButton(enabled = !persona.busy, onClick = actions.reloadPersona) { Text(strings.get(R.string.chat_provider_reload)) }
        }
        if (persona.selection.unavailable) Text(strings.get(R.string.chat_persona_unavailable))
        if (persona.selection.recovered) Text(strings.get(R.string.chat_persona_recovered))
    }
}
