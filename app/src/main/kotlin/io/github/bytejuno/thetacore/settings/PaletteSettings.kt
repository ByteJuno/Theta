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
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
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
    val summary = strings.get(R.string.palette_summary, strings.get(accentLabel), strings.get(saved.night.label))
    SettingsLink(title, if (saved.style == PaletteStyle.ORIGINAL) summary
        else if (saved.style == PaletteStyle.MONO) strings.get(R.string.palette_summary,
            strings.get(saved.style.label), strings.get(saved.night.label))
        else strings.get(R.string.palette_summary, strings.get(saved.style.label), summary),
        enabled = enabled, leadingContent = {
            Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        }) { open = true }
    if (!open || state.loading) return
    var accent by rememberSaveable(saved, preference.dynamic) { mutableStateOf(saved.accent) }
    var night by rememberSaveable(saved) { mutableStateOf(saved.night) }
    var style by rememberSaveable(saved) { mutableStateOf(saved.style) }
    var choosingStyle by rememberSaveable { mutableStateOf(false) }
    val darkNow = MaterialTheme.colorScheme.surface.luminance() < .5f
    var dark by rememberSaveable { mutableStateOf(darkNow) }
    val draft = BuiltInPalette(accent, night, style)
    val preview = preference.copy(palette = draft)
    ThetaDialog(title = title, wide = true, onDismissRequest = { open = false },
        confirmLabel = strings.get(R.string.chat_save), confirmEnabled = enabled && draft != saved,
        onConfirm = { state.setPalette(draft); open = false }, dismissLabel = strings.get(R.string.cancel)) {
        val scroll = rememberScrollState()
        LaunchedEffect(choosingStyle) { scroll.scrollTo(0) }
        Column(Modifier.fillMaxWidth().verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                ThetaFilterChip(!dark, { dark = false }, strings.get(R.string.settings_theme_light))
                ThetaFilterChip(dark, { dark = true }, strings.get(R.string.settings_theme_dark))
            }
            if (!choosingStyle) PalettePreview(preview, dark)
            SettingsLink(strings.get(R.string.palette_style), strings.get(if (choosingStyle) R.string.palette_close else style.label)) {
                choosingStyle = !choosingStyle
            }
            if (choosingStyle) {
                PaletteStyleOptions(preview, dark) { style = it; choosingStyle = false }
                return@Column
            }
            if (style == PaletteStyle.MONO) SettingsHintText(strings.get(R.string.palette_mono_hint))
            else if (preference.dynamic) SettingsHintText(strings.get(R.string.palette_wallpaper_note))
            else {
                val source = if (style == PaletteStyle.ORIGINAL) R.string.palette_accent else R.string.palette_seed
                Text(strings.get(R.string.palette_summary, strings.get(source), strings.get(accent.label)),
                    style = MaterialTheme.typography.titleMedium)
                FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceEvenly,
                    maxItemsInEachRow = 4) {
                    for (option in Accent.entries) {
                        val selected = option == accent
                        val description = strings.get(option.label)
                        Box(Modifier.size(48.dp).clip(CircleShape)
                            .selectable(selected, role = Role.RadioButton) { accent = option }
                            .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
                            val tone = if (option == Accent.COBALT && style == PaletteStyle.ORIGINAL)
                                thetaBrandScheme(darkNow).primary else if (darkNow) option.night else option.day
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
            ThetaTextButton(onClick = {
                night = NightSurface.DEFAULT
                style = PaletteStyle.ORIGINAL
                if (!preference.dynamic) accent = Accent.COBALT
            },
                enabled = style != PaletteStyle.ORIGINAL || night != NightSurface.DEFAULT || (!preference.dynamic && accent != Accent.COBALT),
                modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(strings.get(R.string.subagents_reset)) }
        }
    }
}

@Composable
private fun PaletteStyleOptions(preference: ThemePreference, dark: Boolean, select: (PaletteStyle) -> Unit) {
    val strings = uiStrings()
    val base = systemPalette(LocalContext.current, dark, preference.dynamic)
    val colors = MaterialTheme.colorScheme
    val density = androidx.compose.ui.platform.LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val across = if (maxWidth.value / density.fontScale >= 260f) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in PaletteStyle.entries.chunked(across)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (option in row) {
                        val selected = preference.palette.style == option
                        val palette = preference.palette.copy(style = option)
                        val sample = remember(preference.dynamic, preference.uiStyle, palette, dark, base.primary) {
                            builtInTheme(preference.copy(palette = palette), dark, base).colors
                        }
                        val hyper = LocalThetaThemeTokens.current.hyper
                        val isDark = colors.surface.luminance() < 0.5f
                        val bg = if (selected) colors.primaryContainer.copy(alpha = if (isDark) 0.45f else 0.65f) else colors.surfaceContainerHigh
                        val content: @Composable ColumnScope.() -> Unit = {
                            Row(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape)) {
                                for (tone in listOf(sample.primary, sample.secondary, sample.tertiary, sample.primaryContainer)) {
                                    Box(Modifier.weight(1f).fillMaxHeight().background(tone))
                                }
                            }
                            Text(strings.get(option.label), style = MaterialTheme.typography.labelLarge)
                        }
                        if (hyper) {
                            val tileCorner = thetaCorner(Corner.TILE)
                            val rim = if (selected) colors.primary else colors.outlineVariant.copy(alpha = if (isDark) 0.20f else 0.16f)
                            WithSafeSquircle {
                                Column(
                                    Modifier.weight(1f)
                                        .squircleSurface(color = bg, cornerRadius = tileCorner)
                                        .squircleBorder(if (selected) 1.5.dp else 0.5.dp, rim, cornerRadius = tileCorner)
                                        .selectable(selected, role = Role.RadioButton) { select(option) }
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    content = content,
                                )
                            }
                        } else {
                            val shape = thetaShape(Corner.TILE)
                            val border = if (selected) Modifier.border(2.dp, colors.primary, shape) else Modifier
                            Column(Modifier.weight(1f).clip(shape).background(colors.surfaceContainerHigh).then(border)
                                .selectable(selected, role = Role.RadioButton) { select(option) }.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                content = content)
                        }
                    }
                    if (row.size < across) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun PalettePreview(preference: ThemePreference, dark: Boolean) {
    val context = LocalContext.current
    val base = systemPalette(context, dark, preference.dynamic)
    val theme = remember(preference, dark, base) { builtInTheme(preference, dark, base) }
    CompositionLocalProvider(LocalThetaThemeTokens provides theme.tokens, LocalContentColor provides theme.colors.onSurface) {
        MaterialTheme(colorScheme = theme.colors) {
            if (theme.tokens.hyper) {
                val miuix = remember(theme.colors, dark) { miuixColorsFrom(theme.colors, dark) }
                MiuixTheme(colors = miuix) { ThemeChatPreview() }
            } else ThemeChatPreview()
        }
    }
}
