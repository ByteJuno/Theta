package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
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
internal fun PersonaSettingsScreen(host: ThetaApplication, enabled: Boolean, back: () -> Unit,
    onPlugins: (() -> Unit)?, onCharacters: () -> Unit) {
    val persona = rememberChatPersonaSelection(host)
    PersonaSettingsContent(persona.state, enabled, back, onPlugins, persona::load, persona::select, onCharacters)
}

@Composable
internal fun PersonaSettingsContent(state: io.github.bytejuno.thetacore.chat.ChatPersonaState,
    enabled: Boolean, back: () -> Unit, onPlugins: (() -> Unit)?, reload: () -> Unit,
    select: (String?) -> Unit, onCharacters: () -> Unit) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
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
            SettingsEmptyStateCard(R.drawable.ic_settings_persona, strings.get(R.string.settings_personas_empty_title),
                strings.get(R.string.settings_personas_empty_hint), strings.get(R.string.settings_open_extensions),
                onAction = onPlugins)
            return@SettingsPage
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
}
