package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.dynamiccolor.ColorSpec.SpecVersion.SPEC_2021
import com.materialkolor.hct.Hct
import com.materialkolor.palettes.TonalPalette
import com.materialkolor.scheme.*
import io.github.bytejuno.thetacore.R

/** Preserve the original palette unless the user explicitly selects generated colors. */
internal enum class PaletteStyle(val label: Int) {
    ORIGINAL(R.string.palette_original), TONAL(R.string.palette_tonal), NEUTRAL(R.string.palette_neutral),
    VIBRANT(R.string.palette_vibrant), EXPRESSIVE(R.string.palette_expressive), RAINBOW(R.string.palette_rainbow),
    FRUIT(R.string.palette_fruit), MONO(R.string.palette_mono), FIDELITY(R.string.palette_fidelity),
    CONTENT(R.string.palette_content), CMF(R.string.palette_cmf),
}

/** Both renderers consume the same roles. Keep host error colors independent of the seed. */
internal fun PaletteStyle.generate(base: ColorScheme, seed: Color, dark: Boolean): ColorScheme {
    val hct = Hct.fromInt(seed.toArgb())
    val scheme = when (this) {
        PaletteStyle.ORIGINAL -> return base
        PaletteStyle.TONAL -> SchemeTonalSpot(hct, dark, 0.0, SPEC_2021)
        PaletteStyle.NEUTRAL -> SchemeNeutral(hct, dark, 0.0, SPEC_2021)
        PaletteStyle.VIBRANT -> SchemeVibrant(hct, dark, 0.0, SPEC_2021)
        PaletteStyle.EXPRESSIVE -> SchemeExpressive(hct, dark, 0.0, SPEC_2021)
        PaletteStyle.RAINBOW -> SchemeRainbow(hct, dark, 0.0, SPEC_2021)
        PaletteStyle.FRUIT -> SchemeFruitSalad(hct, dark, 0.0, SPEC_2021)
        PaletteStyle.MONO -> SchemeMonochrome(hct, dark, 0.0, SPEC_2021)
        PaletteStyle.FIDELITY -> SchemeFidelity(hct, dark, 0.0, SPEC_2021)
        PaletteStyle.CONTENT -> SchemeContent(hct, dark, 0.0, SPEC_2021)
        // Theta's CMF treatment keeps surfaces near-neutral and gives the selected seed one vivid accent.
        PaletteStyle.CMF -> SchemeMonochrome(hct, dark, 0.0, SPEC_2021)
    }
    val cmf = this == PaletteStyle.CMF
    val primary = if (cmf) TonalPalette.fromHueAndChroma(hct.hue, 72.0) else scheme.primaryPalette
    val secondary = if (cmf) TonalPalette.fromHueAndChroma(hct.hue, 12.0) else scheme.secondaryPalette
    val tertiary = scheme.tertiaryPalette
    val surface = scheme.neutralPalette
    val variant = scheme.neutralVariantPalette
    fun TonalPalette.at(day: Int, night: Int) = Color(tone(if (dark) night else day))
    // Stable tones keep labels readable against both the selected role and the surrounding canvas.
    val ink = primary.at(if (this == PaletteStyle.MONO) 12 else 36, if (this == PaletteStyle.MONO) 96 else 82)
    return base.copy(
        primary = ink, onPrimary = primary.at(100, 14), inversePrimary = primary.at(82, 36), surfaceTint = ink,
        primaryContainer = primary.at(90, 28), onPrimaryContainer = primary.at(16, 94),
        secondary = secondary.at(36, 82), onSecondary = secondary.at(100, 14),
        secondaryContainer = secondary.at(90, 28), onSecondaryContainer = secondary.at(16, 94),
        tertiary = tertiary.at(36, 82), onTertiary = tertiary.at(100, 14),
        tertiaryContainer = tertiary.at(90, 28), onTertiaryContainer = tertiary.at(16, 94),
        background = surface.at(97, 6), onBackground = surface.at(9, 94),
        surface = surface.at(97, 6), onSurface = surface.at(9, 94),
        surfaceBright = surface.at(99, 24), surfaceDim = surface.at(87, 6),
        surfaceContainerLowest = surface.at(100, 4), surfaceContainerLow = surface.at(95, 11),
        surfaceContainer = surface.at(93, 14), surfaceContainerHigh = surface.at(91, 18),
        surfaceContainerHighest = surface.at(89, 22), surfaceVariant = variant.at(90, 22),
        onSurfaceVariant = variant.at(34, 79), outline = variant.at(48, 63), outlineVariant = variant.at(80, 32),
        inverseSurface = surface.at(20, 90), inverseOnSurface = surface.at(95, 18),
    )
}
