package io.github.bytejuno.thetacore.ui.theme

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

internal enum class NightSurface { DEFAULT, CHARCOAL, BLACK }

/** The light tone also serves as the solid Miuix bubble color in either mode. */
internal enum class Accent(val day: Color, val night: Color) {
    COBALT(Color(0xFF0B57D0), Color(0xFF87BAFF)),
    VIOLET(Color(0xFF6843B8), Color(0xFFC9B5FF)),
    ROSE(Color(0xFFA13368), Color(0xFFFFAED1)),
    RED(Color(0xFFAF393A), Color(0xFFFFB3B1)),
    ORANGE(Color(0xFFA1430F), Color(0xFFFFB58C)),
    AMBER(Color(0xFF805900), Color(0xFFFFD371)),
    GREEN(Color(0xFF237039), Color(0xFF90DCA0)),
    TEAL(Color(0xFF006A67), Color(0xFF79DAD6)),
}

internal data class BuiltInPalette(
    val accent: Accent = Accent.COBALT,
    val night: NightSurface = NightSurface.DEFAULT,
    val style: PaletteStyle = PaletteStyle.ORIGINAL,
)

internal fun systemPalette(context: Context, dark: Boolean, dynamic: Boolean): ColorScheme =
    if (dynamic) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else thetaBrandScheme(dark)

internal data class ThemeAppearance(val colors: ColorScheme, val tokens: ThetaThemeTokens)

/** Wallpaper supplies its own accents. Only the built-in palettes opt in to surface overrides. */
internal fun builtInTheme(preference: ThemePreference, dark: Boolean, base: ColorScheme): ThemeAppearance {
    val hyper = preference.uiStyle == UiStyle.HYPER
    val palette = preference.palette
    val initial = when {
        palette.style != PaletteStyle.ORIGINAL -> palette.style.generate(base,
            if (preference.dynamic) base.primary else palette.accent.day, dark)
        !hyper -> base
        preference.dynamic -> hyperSurfaceOverlay(base, dark)
        else -> hyperBrandScheme(dark)
    }
    val surface = when {
        !dark || palette.night == NightSurface.DEFAULT -> initial
        palette.night == NightSurface.BLACK -> initial.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLowest = Color(0xFF0E0E0E),
            surfaceContainerLow = Color(0xFF161616),
            surfaceContainer = Color(0xFF1C1C1C),
            surfaceVariant = Color(0xFF1C1C1C),
            surfaceContainerHigh = Color(0xFF242424),
            surfaceContainerHighest = Color(0xFF2C2C2C),
        )
        else -> initial.copy(background = Color(0xFF141414), surface = Color(0xFF141414))
    }
    val generated = palette.style != PaletteStyle.ORIGINAL
    val accent = palette.accent.takeUnless { it == Accent.COBALT || preference.dynamic || generated }
    val colors = if (accent == null) surface else {
        val primary = if (dark) accent.night else accent.day
        val light = lerp(Color.White, accent.day, .13f)
        val deep = lerp(Color.Black, accent.day, .60f)
        surface.copy(primary = primary, onPrimary = if (dark) Color(0xFF121316) else Color.White,
            primaryContainer = if (dark) deep else light, onPrimaryContainer = if (dark) light else deep,
            inversePrimary = if (dark) accent.day else accent.night, surfaceTint = primary)
    }
    val tokens = thetaTokens(colors).copy(uiStyle = preference.uiStyle)
    if (!hyper) return ThemeAppearance(colors, tokens)
    val bubble = when {
        generated -> colors.surfaceContainerHigh to colors.onSurface
        accent != null -> lerp(colors.surfaceContainerHigh, colors.primaryContainer, 0.35f) to colors.onSurface
        else -> hyperUserBubbleColors(colors, dark, preference.dynamic)
    }
    return ThemeAppearance(colors, tokens.copy(userBubbleContainer = bubble.first, onUserBubble = bubble.second,
        capsuleContainer = tokens.composerContainer))
}
