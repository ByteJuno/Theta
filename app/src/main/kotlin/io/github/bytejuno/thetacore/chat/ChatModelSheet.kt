package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import top.yukonga.miuix.kmp.utils.overScrollVertical

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatModelSheet(snapshot: ChatUiSnapshot, actions: ChatUiActions, close: () -> Unit) {
    val state = snapshot.models
    val tokens = LocalThetaThemeTokens.current
    val busy = state.saving || snapshot.persona.busy
    var requested by remember { mutableStateOf<ModelRef?>(null) }
    LaunchedEffect(requested, state) {
        if (requested != null && !state.saving && state.error == null && requested == state.catalog.bindings.activeChatModelRef) close()
    }
    ProviderModelSheet(state.catalog, ModelPurpose.CHAT, !busy && !snapshot.chat.active && !snapshot.chat.pending && !snapshot.chat.loading,
        busy, state.error, close, select = { ref ->
            requested = ref
            actions.selectModel(requireNotNull(ref))
        }, manage = { close(); actions.providers() }, sessionWindow = snapshot.chat.contextWindowTokens,
        header = {
            Column {
                Text(uiStrings().get(R.string.chat_session_model_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
                ChatPersonaChoices(snapshot, actions, !busy && !snapshot.chat.active && !snapshot.chat.pending && !snapshot.chat.loading)
            }
        },
        groupByProvider = true, horizontalContentPadding = if (tokens.hyper) 0.dp else 16.dp)
}

@Composable
private fun ChatPersonaChoices(snapshot: ChatUiSnapshot, actions: ChatUiActions, enabled: Boolean) {
    val strings = uiStrings()
    val persona = snapshot.persona
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(strings.get(R.string.chat_persona), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                ThetaFilterChip(persona.selection.id == null, { actions.selectPersona(null) }, strings.get(R.string.chat_persona_none), enabled = enabled)
            }
            items(persona.personas, key = { it.id }) { p ->
                ThetaFilterChip(persona.selection.id == p.id, { actions.selectPersona(p.id) }, p.name, enabled = enabled)
            }
        }
        if (persona.error) {
            Text(strings.get(R.string.chat_persona_failed), color = MaterialTheme.colorScheme.error)
            TextButton(enabled = !persona.busy, onClick = actions.reloadPersona) { Text(strings.get(R.string.chat_provider_reload)) }
        }
        if (persona.selection.unavailable) Text(strings.get(R.string.chat_persona_unavailable))
        if (persona.selection.recovered) Text(strings.get(R.string.chat_persona_recovered))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPersonaSheet(snapshot: ChatUiSnapshot, actions: ChatUiActions, close: () -> Unit) {
    val strings = uiStrings()
    val persona = snapshot.persona
    val busy = persona.busy || snapshot.models.saving
    val enabled = !busy && !snapshot.chat.active && !snapshot.chat.pending && !snapshot.chat.loading
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    ThetaBottomSheet(
        onDismissRequest = close,
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier).navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = if (tokens.hyper) 0.dp else 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (tokens.hyper) 14.dp else 10.dp),
        ) {
            item { Text(strings.get(R.string.chat_persona), style = MaterialTheme.typography.titleLarge) }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    ThetaFilterChip(persona.selection.id == null, { actions.selectPersona(null) },
                        strings.get(R.string.chat_persona_none), enabled = enabled)
                }
                items(persona.personas, key = { it.id }) { p ->
                    ThetaFilterChip(persona.selection.id == p.id, { actions.selectPersona(p.id) }, p.name, enabled = enabled)
                }
            } }
            if (persona.error) item {
                Text(strings.get(R.string.chat_persona_failed), color = MaterialTheme.colorScheme.error)
                TextButton(enabled = !busy, onClick = actions.reloadPersona) { Text(strings.get(R.string.chat_provider_reload)) }
            }
            if (persona.selection.unavailable) item { Text(strings.get(R.string.chat_persona_unavailable)) }
            if (persona.selection.recovered) item { Text(strings.get(R.string.chat_persona_recovered)) }
            item { Text(strings.get(R.string.chat_persona_next_run), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            item {
                SettingsCardDivider(insetStart = 0.dp)
                TextButton(
                    onClick = { close(); actions.personas() },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Text(strings.get(R.string.settings_personas_skills))
                }
            }
        }
    }
}
