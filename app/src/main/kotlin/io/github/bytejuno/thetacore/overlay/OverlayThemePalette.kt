package io.github.bytejuno.thetacore.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.PluginTheme
import io.github.bytejuno.thetacore.ui.theme.ThemeAppearance
import io.github.bytejuno.thetacore.ui.theme.ThemePreference
import io.github.bytejuno.thetacore.ui.theme.builtInTheme
import io.github.bytejuno.thetacore.ui.theme.corner
import io.github.bytejuno.thetacore.ui.theme.resolvePluginTheme
import io.github.bytejuno.thetacore.ui.theme.systemPalette
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import kotlin.math.roundToInt

/** In-memory cache of resolved plugin themes so platform-View overlays never do I/O on main. */
@Volatile
private var cachedPluginThemes: List<PluginTheme> = emptyList()

internal fun updateOverlayPluginThemes(themes: List<PluginTheme>) {
    cachedPluginThemes = themes
}

/** Resolved Android ARGB colors and corner radii shared by platform-View overlays. */
internal data class OverlayThemePalette(
    val dark: Boolean,
    val hyper: Boolean,
    val surface: Int,
    val surfaceHigh: Int,
    val surfaceInput: Int,
    val border: Int,
    val divider: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val hintText: Int,
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val error: Int,
    val errorContainer: Int,
    val onErrorContainer: Int,
    val success: Int,
    val warning: Int,
    val warningContainer: Int,
    val shadowTint: Int,
    val borderWidthDp: Float,
    val cardCornerDp: Int,
    val sheetCornerDp: Int,
    val buttonCornerDp: Int,
    val inputCornerDp: Int,
) {
    fun ripple(neutral: Boolean = true): Int = when {
        !neutral -> withAlpha(onPrimary, 0x40)
        dark -> AndroidColor.argb(0x30, 0xFF, 0xFF, 0xFF)
        else -> withAlpha(onSurface, 0x20)
    }

    fun disabledForeground(color: Int): Int = withAlpha(color, 0x61)

    companion object {
        fun withAlpha(argb: Int, alpha: Int): Int =
            AndroidColor.argb(alpha.coerceIn(0, 255), AndroidColor.red(argb), AndroidColor.green(argb), AndroidColor.blue(argb))
    }
}

internal fun overlayThemePaletteFor(context: Context, preference: ThemePreference): OverlayThemePalette {
    val systemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    val dark = preference.isDark(systemDark)
    val base = systemPalette(context, dark, preference.dynamic)
    val pluginMatch = preference.themeKey?.let { key ->
        cachedPluginThemes.firstOrNull { it.key == key }
            ?.let { theme ->
                val pluginBase = systemPalette(context, dark, theme.useDynamicColor)
                resolvePluginTheme(theme, pluginBase, dark)?.let {
                    ThemeAppearance(it.colors, it.tokens.copy(uiStyle = preference.uiStyle))
                }
            }
    }
    val appearance = pluginMatch ?: builtInTheme(
        if (preference.themeKey == null) preference else preference.copy(themeKey = null, dynamic = false),
        dark,
        base,
    )
    val colors = appearance.colors
    val tokens = appearance.tokens
    val cardSurface = if (dark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    val surfaceArgb = OverlayThemePalette.withAlpha(cardSurface.toArgb(), if (dark) 0xF5 else 0xFA)
    val borderColor = if (tokens.hyper) {
        if (dark) Color.White.copy(alpha = 0.14f) else colors.outlineVariant.copy(alpha = 0.28f)
    } else {
        colors.outlineVariant.copy(alpha = if (dark) 0.28f else 0.42f)
    }
    val dividerColor = if (dark) Color.White.copy(alpha = 0.12f) else colors.outlineVariant.copy(alpha = 0.30f)
    val successColor = if (dark) AndroidColor.rgb(74, 222, 128) else AndroidColor.rgb(34, 197, 94)
    val warningColor = if (dark) AndroidColor.rgb(255, 209, 128) else AndroidColor.rgb(217, 119, 6)
    val warningContainerColor = if (dark) AndroidColor.argb(0x36, 255, 209, 128) else AndroidColor.argb(0x26, 217, 119, 6)
    val shadowTintColor = OverlayThemePalette.withAlpha(colors.primary.toArgb(), if (dark) 0x60 else 0x36)
    return OverlayThemePalette(
        dark = dark,
        hyper = tokens.hyper,
        surface = surfaceArgb,
        surfaceHigh = colors.surfaceContainerHigh.toArgb(),
        surfaceInput = colors.surfaceContainerHighest.toArgb(),
        border = borderColor.toArgb(),
        divider = dividerColor.toArgb(),
        onSurface = colors.onSurface.toArgb(),
        onSurfaceVariant = colors.onSurfaceVariant.toArgb(),
        hintText = colors.onSurfaceVariant.copy(alpha = 0.78f).toArgb(),
        primary = colors.primary.toArgb(),
        onPrimary = colors.onPrimary.toArgb(),
        primaryContainer = colors.primaryContainer.toArgb(),
        onPrimaryContainer = colors.onPrimaryContainer.toArgb(),
        error = colors.error.toArgb(),
        errorContainer = colors.errorContainer.toArgb(),
        onErrorContainer = colors.onErrorContainer.toArgb(),
        success = successColor,
        warning = warningColor,
        warningContainer = warningContainerColor,
        shadowTint = shadowTintColor,
        borderWidthDp = 0.75f,
        cardCornerDp = tokens.corner(Corner.CARD).value.roundToInt().coerceAtLeast(8),
        sheetCornerDp = tokens.corner(Corner.SHEET).value.roundToInt().coerceAtLeast(12),
        buttonCornerDp = tokens.corner(Corner.CONTROL).value.roundToInt().coerceAtLeast(8),
        inputCornerDp = tokens.corner(Corner.TILE).value.roundToInt().coerceAtLeast(8),
    )
}

internal fun resolveOverlayThemePalette(context: Context): OverlayThemePalette =
    overlayThemePaletteFor(context, themePreferenceStore(context.applicationContext).peekSync())
