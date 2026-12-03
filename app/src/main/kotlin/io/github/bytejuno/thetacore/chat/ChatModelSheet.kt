package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import top.yukonga.miuix.kmp.squircle.squircleSurface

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
        }, manage = { close(); actions.providers() }, sessionWindow = snapshot.chat.contextWindowTokens,
        header = { ChatPersonaChoices(snapshot, actions, !busy && !snapshot.chat.active && !snapshot.chat.pending && !snapshot.chat.loading) })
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
                PersonaChoiceChip(strings.get(R.string.chat_persona_none), persona.selection.id == null, enabled) {
                    actions.selectPersona(null)
                }
            }
            items(persona.personas, key = { it.id }) { p ->
                PersonaChoiceChip(p.name, persona.selection.id == p.id, enabled) {
                    actions.selectPersona(p.id)
                }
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

@Composable
private fun PersonaChoiceChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    if (!tokens.hyper) {
        FilterChip(selected, onClick, enabled = enabled, label = { Text(label) })
        return
    }
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val bg = if (selected) colors.primary else if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    val fg = if (selected) colors.onPrimary else colors.onSurface
    Box(
        Modifier
            .squircleSurface(color = bg, cornerRadius = 14.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = fg)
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
    val isDark = colors.surface.luminance() < 0.5f
    ThetaPageWindow { ModalBottomSheet(
        onDismissRequest = close,
        containerColor = if (isDark) colors.surface else colors.surfaceContainerLow,
        shape = tokens.sheetShape,
    ) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(if (tokens.hyper) 14.dp else 10.dp)) {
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
    } }
}
