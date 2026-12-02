package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun AppearanceSettingsScreen(back: () -> Unit) {
    val strings = uiStrings()
    val state = LocalThemePreferenceState.current
    val choices = LocalThemeChoices.current
    val enabled = !state.loading && !state.saving
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    SettingsPage(strings.get(R.string.settings_appearance), back, canGoBack = !state.saving) {
        if (state.loading || state.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.failed) {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.get(R.string.settings_theme_failed), color = colors.error, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = state::load, enabled = enabled) { Text(strings.get(R.string.chat_provider_reload)) }
                }
            }
        }
        SettingsSectionTitle(strings.get(R.string.ui_style_title))
        SettingsCard {
            SettingsRadioRow(strings.get(R.string.ui_style_material), state.preference.uiStyle == UiStyle.MATERIAL3, enabled) {
                state.setUiStyle(UiStyle.MATERIAL3)
            }
            SettingsCardDivider()
            SettingsRadioRow(strings.get(R.string.ui_style_hyper), state.preference.uiStyle == UiStyle.HYPER, enabled,
                subtitle = strings.get(R.string.ui_style_hyper_detail)) { state.setUiStyle(UiStyle.HYPER) }
        }
        SettingsSectionTitle(strings.get(R.string.settings_theme_mode))
        SettingsCard {
            val modes = listOf(
                ThemeMode.SYSTEM to R.string.settings_theme_system,
                ThemeMode.LIGHT to R.string.settings_theme_light,
                ThemeMode.DARK to R.string.settings_theme_dark,
            )
            modes.forEachIndexed { index, (mode, label) ->
                SettingsRadioRow(strings.get(label), state.preference.mode == mode, enabled) { state.setMode(mode) }
                if (index < modes.lastIndex) SettingsCardDivider()
            }
        }
        SettingsSectionTitle(strings.get(R.string.settings_theme_palette))
        val selected = choices.themes.any { it.key == state.preference.themeKey }
        SettingsCard {
            SettingsRadioRow(
                strings.get(R.string.chat_dynamic_color),
                state.preference.themeKey == null && state.preference.dynamic,
                enabled,
            ) { state.setDynamic(true) }
            SettingsCardDivider()
            SettingsRadioRow(
                strings.get(R.string.settings_theme_brand),
                !selected && (state.preference.themeKey != null || !state.preference.dynamic),
                enabled,
            ) { state.setDynamic(false) }
        }
        if (state.themeUnavailable) {
            Text(
                strings.get(R.string.plugin_theme_fallback),
                Modifier.padding(horizontal = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        SettingsSectionTitle(strings.get(R.string.plugin_theme_heading))
        SettingsCard {
            if (choices.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (choices.failed) {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(strings.get(R.string.plugin_theme_load_failed), color = colors.error, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = choices.reload, enabled = enabled && !choices.loading) { Text(strings.get(R.string.chat_provider_reload)) }
                }
            }
            if (!choices.loading && choices.themes.isEmpty()) {
                Text(
                    strings.get(R.string.plugin_theme_empty),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            choices.themes.forEachIndexed { index, theme ->
                SettingsRadioRow(
                    strings.get(R.string.plugin_theme_label, theme.displayName, theme.selection.manifest.name, theme.selection.manifest.id),
                    state.preference.themeKey == theme.key,
                    enabled && !choices.loading,
                ) { state.setTheme(theme.key) }
                if (index < choices.themes.lastIndex) SettingsCardDivider()
            }
        }
        Text(
            strings.get(R.string.plugin_theme_safety),
            Modifier.padding(horizontal = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        SettingsSectionTitle(strings.get(R.string.settings_future_chat))
        SettingsCard {
            Text(
                strings.get(R.string.settings_future_chat_detail),
                Modifier.fillMaxWidth().padding(tokens.pageInset),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
