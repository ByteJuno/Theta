package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.provider.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatModelSheet(snapshot: ChatUiSnapshot, actions: ChatUiActions, close: () -> Unit) {
    val state = snapshot.models
    val busy = state.saving || snapshot.persona.busy
    var requested by remember { mutableStateOf<ModelRef?>(null) }
    LaunchedEffect(requested, state) {
        if (requested != null && !state.saving && state.error == null && requested == state.catalog.bindings.activeChatModelRef) close()
    }
    ProviderModelSheet(state.catalog, ModelPurpose.CHAT, !busy && !snapshot.chat.active && !snapshot.chat.pending && !snapshot.chat.loading,
        busy, state.error, close, select = { ref ->
            requested = ref
            actions.selectModel(requireNotNull(ref))
        }, manage = { close(); actions.providers() }, sessionWindow = snapshot.chat.contextWindowTokens)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPersonaSheet(snapshot: ChatUiSnapshot, actions: ChatUiActions, close: () -> Unit) {
    val strings = uiStrings()
    val persona = snapshot.persona
    val busy = persona.busy || snapshot.models.saving
    val enabled = !busy && !snapshot.chat.active && !snapshot.chat.pending && !snapshot.chat.loading
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    ModalBottomSheet(
        onDismissRequest = close,
        containerColor = if (isDark) colors.surface else colors.surfaceContainerLow,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
    ) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text(strings.get(R.string.chat_persona), style = MaterialTheme.typography.titleLarge) }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(persona.selection.id == null, { actions.selectPersona(null) }, enabled = enabled,
                    label = { Text(strings.get(R.string.chat_persona_none)) }) }
                items(persona.personas, key = { it.id }) { p ->
                    FilterChip(persona.selection.id == p.id, { actions.selectPersona(p.id) }, enabled = enabled, label = { Text(p.name) })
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
                HorizontalDivider(Modifier.padding(top = 2.dp), color = colors.outlineVariant.copy(alpha = 0.6f))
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
