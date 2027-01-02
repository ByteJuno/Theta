package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.settings.SettingsLink
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.DataPersona
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaSheetHeader
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ChatModelSheet(snapshot: ChatUiSnapshot, actions: ChatUiActions, close: () -> Unit) {
    val state = snapshot.models
    val strings = uiStrings()
    val busy = state.loading || state.saving || snapshot.persona.busy
    val enabled = !busy && !snapshot.chat.active && !snapshot.chat.pending && !snapshot.chat.loading
    val listState = rememberLazyListState()
    // The follow row clears the radio selection, but effort always belongs to the effective model.
    val options = remember(state.catalog) { state.catalog.reasoningOptions() }
    val model = state.catalog.availableChatModel()
    val catalog = snapshot.quickChoice?.let { choice ->
        state.catalog.copy(bindings = state.catalog.bindings.copy(activeChatModelRef = choice.model))
    } ?: state.catalog
    // Bring effort controls back into view even when the model was picked far down a filtered list.
    var requested by remember(snapshot.chat.sessionId) { mutableStateOf<ModelRef?>(null) }
    var following by remember(snapshot.chat.sessionId) { mutableStateOf(false) }
    LaunchedEffect(requested, following, state, snapshot.quickChoice) {
        if (state.saving || (requested == null && !following)) return@LaunchedEffect
        if (state.error != null) {
            requested = null
            following = false
            listState.scrollToItem(0)
        } else if (requested == catalog.bindings.activeChatModelRef) {
            requested = null
            following = false
            if (options.isEmpty()) close() else listState.scrollToItem(0)
        }
    }
    val all = remember(catalog) { catalog.choices(ModelPurpose.CHAT, String()) }
    val showProviders = remember(all) { all.any { it.ref.providerId != all.first().ref.providerId } }
    var query by rememberSaveable(snapshot.chat.sessionId) { mutableStateOf(String()) }
    val groups = remember(all, query) {
        val rows = all.modelResults(query) { rank(it.ref.modelId, it.label, it.provider) }
        rows.groupBy { it.ref.providerId }.values.toList()
    }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true, horizontalInset = 20.dp) {
        val focus = LocalFocusManager.current
        LazyColumn(Modifier.fillMaxWidth().selectableGroup().navigationBarsPadding(), state = listState,
            contentPadding = PaddingValues(bottom = 12.dp)) {
            item(key = -1) {
                ThetaSheetHeader(strings.get(if (snapshot.quickChoice == null) R.string.chat_session_model_title
                    else R.string.quick_model_title), close)
                if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
                state.error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
                if (model != null && options.isNotEmpty()) {
                    ModelEffortOptions(model.parameters.reasoningLevel, options, enabled) {
                        focus.clearFocus()
                        actions.selectReasoningLevel(it)
                    }
                }
            }
            if (all.size > 6 || query.isNotEmpty()) item(key = -2) {
                ThetaSearchField(query, { query = it; listState.requestScrollToItem(0) },
                    strings.get(R.string.providers_search), Modifier.padding(vertical = 6.dp))
            }
            actions.followChatModel?.let { follow ->
                item(key = -3) {
                    ChatChoiceRow(strings.get(R.string.subagents_follow), snapshot.quickChoice?.model == null, enabled) {
                        focus.clearFocus()
                        requested = null
                        following = true
                        follow()
                    }
                }
            }
            groups.forEach { group ->
                if (showProviders) item {
                    Text(group.first().provider, Modifier.padding(top = 12.dp, bottom = 2.dp),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(group, key = ModelChoice::listKey) { choice ->
                    ChatChoiceRow(choice.label, choice.ref == catalog.bindings.activeChatModelRef, enabled) {
                        focus.clearFocus()
                        following = false
                        requested = choice.ref
                        actions.selectModel(choice.ref)
                    }
                }
            }
            if (!busy && groups.isEmpty() && state.error == null) item {
                Text(strings.get(if (all.isEmpty()) R.string.subagents_empty else R.string.providers_no_matches),
                    Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ChatIdentitySheet(snapshot: ChatUiSnapshot, actions: ChatUiActions, close: () -> Unit) {
    val strings = uiStrings()
    val busy = snapshot.models.saving || snapshot.persona.busy
    val enabled = !busy && !snapshot.chat.active && !snapshot.chat.pending && !snapshot.chat.loading
    val persona = snapshot.persona
    val character = snapshot.chat.character
    var story by rememberSaveable(snapshot.chat.sessionId) { mutableStateOf(false) }
    var choosingPersona by rememberSaveable(snapshot.chat.sessionId) { mutableStateOf(false) }
    if (story && character != null && actions.saveStory != null && snapshot.chat.sessionId != null) {
        CharacterStoryEditor(snapshot.chat.sessionId, character, actions.saveStory) { story = false }
        return
    }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true, horizontalInset = 20.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
            ThetaSheetHeader(strings.get(R.string.identity_title), close)
            if (character != null && actions.saveStory != null && snapshot.chat.sessionId != null) {
                SettingsLink(strings.get(R.string.character_story), character.card.name, enabled = enabled) { story = true }
            } else if (character == null && (persona.personas.isNotEmpty() || persona.error ||
                    persona.selection.unavailable || persona.selection.recovered)) {
                ChatPersonaChoices(persona, actions, enabled) { choosingPersona = true }
            }
            actions.characters?.let { open ->
                SettingsLink(strings.get(R.string.character_library), null, enabled = !busy) { close(); open() }
            }
            SettingsLink(strings.get(R.string.identity_personas), null, enabled = !busy) { close(); actions.personas() }
        }
    }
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
                Icon(thetaIconPainter(R.drawable.ic_chat_chevron_down), null, Modifier.size(16.dp))
            }
        } else {
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
