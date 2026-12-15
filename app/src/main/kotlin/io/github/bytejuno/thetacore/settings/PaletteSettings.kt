package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val Accent.label get() = when (this) {
    Accent.COBALT -> R.string.palette_cobalt
    Accent.VIOLET -> R.string.palette_violet
    Accent.ROSE -> R.string.palette_rose
    Accent.RED -> R.string.palette_red
    Accent.ORANGE -> R.string.palette_orange
    Accent.AMBER -> R.string.palette_amber
    Accent.GREEN -> R.string.palette_green
    Accent.TEAL -> R.string.palette_teal
}
private val NightSurface.label get() = when (this) {
    NightSurface.DEFAULT -> R.string.palette_default
    NightSurface.CHARCOAL -> R.string.palette_charcoal
    NightSurface.BLACK -> R.string.palette_black
}

@Composable
internal fun PaletteSettings(state: ThemePreferenceState, enabled: Boolean) {
    val strings = uiStrings()
    val preference = state.preference
    val saved = preference.palette
    var open by rememberSaveable { mutableStateOf(false) }
    val title = strings.get(R.string.palette_title)
    val accentLabel = if (preference.dynamic) R.string.palette_wallpaper else saved.accent.label
    SettingsLink(title, strings.get(R.string.palette_summary, strings.get(accentLabel), strings.get(saved.night.label)),
        enabled = enabled, leadingContent = {
            Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        }) { open = true }
    if (!open || state.loading) return
    var accent by rememberSaveable(saved, preference.dynamic) { mutableStateOf(saved.accent) }
    var night by rememberSaveable(saved) { mutableStateOf(saved.night) }
    val darkNow = MaterialTheme.colorScheme.surface.luminance() < .5f
    var dark by rememberSaveable { mutableStateOf(darkNow) }
    val draft = BuiltInPalette(accent, night)
    ThetaDialog(title = title, wide = true, onDismissRequest = { open = false },
        confirmLabel = strings.get(R.string.chat_save), confirmEnabled = enabled && draft != saved,
        onConfirm = { state.setPalette(draft); open = false }, dismissLabel = strings.get(R.string.cancel)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                ThetaFilterChip(!dark, { dark = false }, strings.get(R.string.settings_theme_light))
                ThetaFilterChip(dark, { dark = true }, strings.get(R.string.settings_theme_dark))
            }
            PalettePreview(preference.copy(palette = draft), dark)
            if (preference.dynamic) SettingsHintText(strings.get(R.string.palette_wallpaper_note))
            else {
                Text(strings.get(R.string.palette_summary, strings.get(R.string.palette_accent), strings.get(accent.label)),
                    style = MaterialTheme.typography.titleMedium)
                FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceEvenly,
                    maxItemsInEachRow = 4) {
                    for (option in Accent.entries) {
                        val selected = option == accent
                        val description = strings.get(option.label)
                        Box(Modifier.size(48.dp).clip(CircleShape)
                            .selectable(selected, role = Role.RadioButton) { accent = option }
                            .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
                            val tone = if (darkNow) option.night else option.day
                            val rim = if (selected) Modifier.border(2.dp, tone, CircleShape) else Modifier
                            Box(rim.size(42.dp).padding(5.dp).background(tone, CircleShape), contentAlignment = Alignment.Center) {
                                if (selected) Box(Modifier.size(10.dp).background(if (darkNow) Color.Black else Color.White, CircleShape))
                            }
                        }
                    }
                }
            }
            Text(strings.get(R.string.palette_night), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (option in NightSurface.entries) {
                    ThetaFilterChip(night == option, { night = option; dark = true }, strings.get(option.label))
                }
            }
            TextButton(onClick = { night = NightSurface.DEFAULT; if (!preference.dynamic) accent = Accent.COBALT },
                enabled = night != NightSurface.DEFAULT || (!preference.dynamic && accent != Accent.COBALT),
                modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(strings.get(R.string.subagents_reset)) }
        }
    }
}

@Composable
private fun PalettePreview(preference: ThemePreference, dark: Boolean) {
    val context = LocalContext.current
    val theme = builtInTheme(preference, dark, systemPalette(context, dark, preference.dynamic))
    CompositionLocalProvider(LocalThetaThemeTokens provides theme.tokens, LocalContentColor provides theme.colors.onSurface) {
        MaterialTheme(colorScheme = theme.colors) {
            if (theme.tokens.hyper) {
                val miuix = remember(theme.colors, dark) { miuixColorsFrom(theme.colors, dark) }
                MiuixTheme(colors = miuix) { ThemeChatPreview() }
            } else ThemeChatPreview()
        }
    }
}
