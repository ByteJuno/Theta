package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.rememberChatPersonaSelection
import io.github.bytejuno.thetacore.plugin.PluginPromptData
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PersonaSettingsScreen(host: ThetaApplication, enabled: Boolean, back: () -> Unit, onPlugins: (() -> Unit)? = null) {
    val persona = rememberChatPersonaSelection(host)
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf(PluginPromptData()) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    fun reload() {
        loading = true; failed = false; persona.load()
        scope.launch {
            try { data = host.plugins.activePromptData() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            finally { loading = false }
        }
    }
    LaunchedEffect(host) { reload() }
    PersonaSettingsContent(persona.state, data, loading, failed, enabled, back, onPlugins, ::reload, persona::select)
}

@Composable
internal fun PersonaSettingsContent(state: io.github.bytejuno.thetacore.chat.ChatPersonaState, data: PluginPromptData,
    loading: Boolean, failed: Boolean, enabled: Boolean, back: () -> Unit, onPlugins: (() -> Unit)?,
    reload: () -> Unit, select: (String?) -> Unit) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    SettingsPage(
        strings.get(R.string.settings_personas_skills),
        back,
        canGoBack = !state.busy,
        headerAction = {
            TextButton(enabled = !loading && !state.busy, onClick = reload) {
                Text(strings.get(R.string.settings_persona_refresh))
            }
        },
    ) {
        if (loading || state.busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        val isEmptyState = !loading && !state.busy && !state.error && !failed && data.errors.isEmpty() &&
            state.personas.isEmpty() && data.skills.isEmpty() && state.selection.id == null && !state.selection.unavailable
        if (!enabled && !isEmptyState) {
            SettingsHintText(strings.get(R.string.settings_persona_busy))
        }
        if (state.error || failed || data.errors.isNotEmpty()) {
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
            Text(
                strings.get(R.string.chat_persona_unavailable),
                Modifier.padding(horizontal = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        if (state.selection.recovered) {
            Text(
                strings.get(R.string.chat_persona_recovered),
                Modifier.padding(horizontal = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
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
                    subtitle = item.id,
                    selected = state.selection.id == item.id,
                    enabled = enabled && !state.busy,
                    onClick = { select(item.id) },
                )
            }
            if (!loading && !state.busy && state.personas.isEmpty()) {
                SettingsCardDivider()
                Text(
                    strings.get(R.string.chat_persona_empty),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Text(
            strings.get(R.string.chat_persona_next_run),
            Modifier.padding(horizontal = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        SettingsSectionTitle(strings.get(R.string.settings_skills))
        SettingsCard {
            if (!loading && data.skills.isEmpty()) {
                Text(
                    strings.get(R.string.settings_skills_empty),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            data.skills.forEachIndexed { index, skill ->
                if (index > 0) SettingsCardDivider()
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(skill.name, style = MaterialTheme.typography.titleSmall)
                    Text(skill.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
        Text(
            strings.get(R.string.settings_skills_detail),
            Modifier.padding(horizontal = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        if (onPlugins != null) {
            ThetaSecondaryButton(onClick = onPlugins) {
                Text(strings.get(R.string.settings_open_extensions))
            }
        }
    }
}
