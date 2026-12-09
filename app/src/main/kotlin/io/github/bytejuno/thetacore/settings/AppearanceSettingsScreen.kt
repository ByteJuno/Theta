package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun AppearanceSettingsScreen(back: () -> Unit) {
    val strings = uiStrings()
    val state = LocalThemePreferenceState.current
    val choices = LocalThemeChoices.current
    val enabled = !state.loading && !state.saving
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    SettingsPage(strings.get(R.string.settings_appearance), back, canGoBack = !state.saving) {
        ThemeChatPreview()
        if (state.loading || state.saving) ThetaLinearProgress(Modifier.fillMaxWidth())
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
            SettingsRadioRow(
                label = strings.get(R.string.ui_style_material),
                selected = state.preference.uiStyle == UiStyle.MATERIAL3,
                enabled = enabled,
                subtitle = strings.get(R.string.ui_style_material_detail),
            ) {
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
            SettingsHintText(strings.get(R.string.plugin_theme_fallback))
        }
        SettingsSectionTitle(strings.get(R.string.plugin_theme_heading))
        SettingsCard {
            if (choices.loading) ThetaLinearProgress(Modifier.fillMaxWidth())
            if (choices.failed) {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(strings.get(R.string.plugin_theme_load_failed), color = colors.error, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = choices.reload, enabled = enabled && !choices.loading) { Text(strings.get(R.string.chat_provider_reload)) }
                }
            }
            if (!choices.loading && !choices.failed && choices.themes.isEmpty()) {
                Text(
                    strings.get(R.string.plugin_theme_empty),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            choices.themes.forEachIndexed { index, theme ->
                SettingsRadioRow(
                    theme.displayName,
                    state.preference.themeKey == theme.key,
                    enabled && !choices.loading,
                    subtitle = theme.selection.manifest.name,
                ) { state.setTheme(theme.key) }
                if (index < choices.themes.lastIndex) SettingsCardDivider()
            }
        }
        SettingsHintText(strings.get(R.string.plugin_theme_safety))
        SettingsCard {
            Column(Modifier.padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(strings.get(R.string.settings_future_chat), style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant)
                Text(strings.get(R.string.settings_future_chat_detail), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ThemeChatPreview() {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val previewContent: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                strings.get(R.string.settings_preview_badge),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
            if (tokens.hyper) {
                WithSafeSquircle {
                    Box(
                        Modifier.align(Alignment.End)
                            .squircleSurface(
                                color = tokens.userBubbleContainer,
                                topStart = tokens.bubbleCorner,
                                topEnd = tokens.bubbleCorner,
                                bottomStart = tokens.bubbleCorner,
                                bottomEnd = (8 * tokens.cornerScale).dp,
                            )
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        CompositionLocalProvider(LocalContentColor provides tokens.onUserBubble) {
                            Text(strings.get(R.string.settings_preview_user))
                        }
                    }
                }
            } else {
                Surface(
                    Modifier.align(Alignment.End),
                    shape = tokens.bubbleShape,
                    color = tokens.userBubbleContainer,
                    contentColor = tokens.onUserBubble,
                ) {
                    Text(strings.get(R.string.settings_preview_user), Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
                }
            }
            Text(strings.get(R.string.settings_preview_reply), color = tokens.assistantText)
            if (tokens.hyper) WithSafeSquircle {
                Box(Modifier.squircleSurface(color = colors.errorContainer, cornerRadius = 14.dp)) {
                    Text(strings.get(R.string.settings_preview_warning), Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = colors.onErrorContainer)
                }
            } else Surface(color = colors.errorContainer, contentColor = colors.onErrorContainer, shape = tokens.statusShape) {
                Text(strings.get(R.string.settings_preview_warning), Modifier.padding(horizontal = 10.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (tokens.hyper) {
                WithSafeSquircle {
                    Box(
                        Modifier.squircleSurface(color = colors.primary, cornerRadius = 16.dp)
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                    ) {
                        Text(
                            strings.get(R.string.settings_preview_review),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onPrimary,
                        )
                    }
                }
            } else {
                Surface(shape = RoundedCornerShape(16.dp), color = colors.primary, contentColor = colors.onPrimary) {
                    Text(
                        strings.get(R.string.settings_preview_review),
                        Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
    SettingsCard {
        Box(Modifier.fillMaxWidth().padding(10.dp)) {
            if (tokens.hyper) {
                WithSafeSquircle {
                    Box(Modifier.fillMaxWidth().squircleSurface(color = tokens.canvas, cornerRadius = 14.dp)) {
                        previewContent()
                    }
                }
            } else {
                Surface(
                    color = tokens.canvas,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) { previewContent() }
            }
        }
    }
}
