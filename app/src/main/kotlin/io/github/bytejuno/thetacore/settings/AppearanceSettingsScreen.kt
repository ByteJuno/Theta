package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleBorder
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
        SettingsCard {
            SettingsDisclosure(strings.get(R.string.settings_preview_badge), enabled = enabled) {
                ThemeChatPreview()
            }
        }
        if (state.loading || state.saving) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (state.failed) {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.get(R.string.settings_theme_failed), color = colors.error, style = MaterialTheme.typography.bodyMedium)
                    ThetaTextButton(onClick = state::load, enabled = enabled) { Text(strings.get(R.string.chat_provider_reload)) }
                }
            }
        }
        SettingsSectionTitle(strings.get(R.string.ui_style_title))
        SettingsCard {
            SettingsRadioRow(strings.get(R.string.ui_style_hyper), state.preference.uiStyle == UiStyle.HYPER, enabled,
                subtitle = strings.get(R.string.ui_style_hyper_detail)) { state.setUiStyle(UiStyle.HYPER) }
            SettingsCardDivider()
            SettingsRadioRow(
                label = strings.get(R.string.ui_style_material),
                selected = state.preference.uiStyle == UiStyle.MATERIAL3,
                enabled = enabled,
                subtitle = strings.get(R.string.ui_style_material_detail),
            ) {
                state.setUiStyle(UiStyle.MATERIAL3)
            }
        }
        DisplaySizeSettings(state, enabled)
        SettingsSectionTitle(strings.get(R.string.settings_theme_mode))
        SettingsCard {
            val modes = listOf(
                ThemeMode.SYSTEM to R.string.settings_theme_system,
                ThemeMode.LIGHT to R.string.settings_theme_light,
                ThemeMode.DARK to R.string.settings_theme_dark,
            )
            SettingsChoiceTiles(
                choices = modes.map { (mode, label) -> mode to strings.get(label) },
                selected = state.preference.mode, enabled = enabled, minimum = 86.dp,
                preview = { mode, ink ->
                    Canvas(Modifier.size(20.dp)) {
                        val radius = size.minDimension * .42f
                        drawCircle(ink, radius, style = Stroke(1.5.dp.toPx()))
                        when (mode) {
                            ThemeMode.LIGHT -> drawCircle(ink, radius * .28f)
                            ThemeMode.DARK -> drawCircle(ink, radius * .75f)
                            ThemeMode.SYSTEM -> drawArc(ink, 90f, 180f, true,
                                Offset(center.x - radius, center.y - radius), Size(radius * 2, radius * 2))
                        }
                    }
                },
            ) { state.setMode(it) }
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
                if (state.preference.palette.accent == Accent.COBALT && state.preference.palette.style == PaletteStyle.ORIGINAL)
                    strings.get(R.string.settings_theme_brand)
                    else strings.get(R.string.palette_built_in),
                !selected && (state.preference.themeKey != null || !state.preference.dynamic),
                enabled,
            ) { state.setDynamic(false) }
            if (state.preference.themeKey == null) {
                SettingsCardDivider()
                PaletteSettings(state, enabled)
            }
        }
        if (state.themeUnavailable) {
            SettingsHintText(strings.get(if (state.preference.palette == BuiltInPalette()) R.string.plugin_theme_fallback
                else R.string.palette_fallback))
        }
        SettingsSectionTitle(strings.get(R.string.plugin_theme_heading))
        SettingsCard {
            if (choices.loading) ThetaLinearProgress(Modifier.fillMaxWidth())
            if (choices.failed) {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(strings.get(R.string.plugin_theme_load_failed), color = colors.error, style = MaterialTheme.typography.bodyMedium)
                    ThetaTextButton(onClick = choices.reload, enabled = enabled && !choices.loading) { Text(strings.get(R.string.chat_provider_reload)) }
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
            SettingsDisclosure(strings.get(R.string.appearance_effects_title), enabled = enabled) {
                SettingsSwitchRow(
                    strings.get(R.string.appearance_blur_title),
                    state.preference.enableBlur,
                    { state.setEnableBlur(it) },
                    strings.get(R.string.appearance_blur_hint),
                    enabled,
                )
            }
            SettingsCardDivider()
            val gestures = state.preference.gestures
            SettingsDisclosure(strings.get(R.string.navigation_gestures), enabled = enabled) {
                SettingsSwitchRow(strings.get(R.string.navigation_swipe), gestures.swipe,
                    { state.setGestures(gestures.copy(swipe = it)) }, strings.get(R.string.navigation_swipe_hint), enabled)
                SettingsSwitchRow(strings.get(R.string.navigation_predictive), gestures.predictive,
                    { state.setGestures(gestures.copy(predictive = it)) }, strings.get(R.string.navigation_predictive_hint), enabled)
            }
        }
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
    val isDark = colors.surface.luminance() < 0.5f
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
                                bottomEnd = tokens.bubbleTail,
                            )
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        CompositionLocalProvider(LocalContentColor provides tokens.onUserBubble) {
                            MessageTextSize {
                                Text(
                                    strings.get(R.string.settings_preview_user),
                                    style = MaterialTheme.typography.bodyLarge.copy(lineHeightStyle = EditorialLineHeightStyle),
                                )
                            }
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
                    MessageTextSize { Text(strings.get(R.string.settings_preview_user), Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.bodyLarge) }
                }
            }
            MessageTextSize {
                Text(
                    strings.get(R.string.settings_preview_reply),
                    color = tokens.assistantText,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        lineHeightStyle = if (tokens.hyper) EditorialLineHeightStyle else MaterialTheme.typography.bodyLarge.lineHeightStyle,
                    ),
                )
            }
            if (tokens.hyper) {
                val (pillBg, pillFg) = thetaStatusPositiveColors(isDark)
                WithSafeSquircle {
                    Box(
                        Modifier.squircleSurface(color = pillBg, cornerRadius = thetaCorner(Corner.TAG))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(
                            strings.get(R.string.chat_tool_complete),
                            color = pillFg,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            } else {
                Text(strings.get(R.string.chat_tool_complete), color = colors.primary, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    SettingsCard {
        Box(Modifier.fillMaxWidth().padding(10.dp)) {
            if (tokens.hyper) {
                WithSafeSquircle {
                    Box(
                        Modifier.fillMaxWidth()
                            .squircleSurface(color = tokens.canvas, cornerRadius = thetaCorner(Corner.TILE))
                            .squircleBorder(0.5.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.16f else 0.12f), cornerRadius = thetaCorner(Corner.TILE)),
                    ) {
                        previewContent()
                    }
                }
            } else {
                Surface(
                    color = tokens.canvas,
                    shape = thetaShape(Corner.CONTROL),
                    modifier = Modifier.fillMaxWidth(),
                ) { previewContent() }
            }
        }
    }
}
