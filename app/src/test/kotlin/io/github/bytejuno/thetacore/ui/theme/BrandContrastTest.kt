package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandContrastTest {
    @Test fun classicSurfacesMatchNeutralTonalTokens() {
        val light = thetaBrandScheme(false)
        assertEquals(Color(0xFFF7F7F7), light.surface)
        assertEquals(Color.White, light.surfaceContainerLowest)
        assertEquals(Color(0xFFF3F3F3), light.surfaceContainerLow)
        assertEquals(Color(0xFFECECEC), light.surfaceContainer)
        assertEquals(Color(0xFFE6E6E6), light.surfaceContainerHigh)
        assertEquals(Color(0xFFDFDFDF), light.surfaceContainerHighest)
        val dark = thetaBrandScheme(true)
        assertEquals(Color(0xFF141414), dark.surface)
        assertEquals(Color(0xFF101010), dark.surfaceContainerLowest)
        assertEquals(Color(0xFF1C1C1C), dark.surfaceContainerLow)
        assertEquals(Color(0xFF282828), dark.surfaceContainer)
        assertEquals(Color(0xFF2F2F2F), dark.surfaceContainerHigh)
        assertEquals(Color(0xFF363636), dark.surfaceContainerHighest)
    }

    @Test fun hyperUserBubbleUsesLightNeutralSurfaceAndCharcoalDarkCanvas() {
        for (dark in listOf(false, true)) {
            val scheme = hyperBrandScheme(dark)
            val (bubble, foreground) = hyperUserBubbleColors(scheme, dark, dynamic = false)
            assertEquals(scheme.surfaceContainerHigh, bubble)
            assertEquals(scheme.onSurface, foreground)
            assertTrue(themeContrast(foreground, bubble) >= 10.0)
        }
        assertEquals(brandColor("#141414"), hyperBrandScheme(true).background)
        assertEquals(brandColor("#141414"), hyperBrandScheme(true).surface)
        assertEquals(brandColor("#F7F7F7"), hyperBrandScheme(false).background)
        for (dark in listOf(false, true)) {
            val classic = thetaBrandScheme(dark)
            assertEquals(classic.primary, hyperBrandScheme(dark).primary)
            assertEquals(classic.primary, thetaTokens(classic).brandAccent)
            assertEquals(classic.surfaceContainerHigh, classic.primaryContainer)
        }
    }

    @Test fun builtInSchemesKeepReadableRolesAndDistinctSurfaces() {
        for (dark in listOf(false, true)) {
            for ((name, scheme) in listOf("Material" to thetaBrandScheme(dark), "Hyper" to hyperBrandScheme(dark))) {
                fun check(fg: Color, bg: Color, minimum: Double, maximum: Double = 21.0) {
                    val ratio = themeContrast(fg.compositeOver(bg), bg)
                    assertTrue("$name dark=$dark $fg on $bg: $ratio outside $minimum..$maximum", ratio in minimum..maximum)
                }
                with(scheme) {
                    val layers = listOf(surfaceContainerLowest, surfaceContainerLow, surfaceContainer,
                        surfaceContainerHigh, surfaceContainerHighest)
                    for (bg in layers + listOf(background, surface, primaryContainer, errorContainer)) {
                        for (fg in listOf(onSurface, onBackground, onSurfaceVariant, primary, error)) check(fg, bg, 4.5)
                    }
                    for (bg in layers + surface) {
                        check(onSurface, bg, 10.0)
                        check(disabledContentColor, bg, 3.0, 8.0)
                        check(outlineVariant, bg, 1.4, 3.5)
                    }
                    check(onErrorContainer, errorContainer, 4.5)
                    check(onPrimaryContainer, primaryContainer, 4.5)
                    check(onSecondaryContainer, secondaryContainer, 4.5)
                    for ((a, b) in layers.zipWithNext()) {
                        assertTrue("$name dark=$dark layers $a -> $b",
                            if (dark) a.luminance() < b.luminance() else a.luminance() > b.luminance())
                    }
                    if (dark) check(surfaceContainerLow, surface, 1.15)
                }
            }
        }
    }
}
