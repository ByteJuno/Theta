package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandContrastTest {
    @Test fun materialBrandSurfacesMatchExpressiveTonalTokens() {
        val light = thetaBrandScheme(false)
        assertEquals(Color(0xFFF7F8FA), light.surface)
        assertEquals(Color.White, light.surfaceContainerLowest)
        assertEquals(Color(0xFFF3F5FA), light.surfaceContainerLow)
        assertEquals(Color(0xFFECEFF7), light.surfaceContainer)
        assertEquals(Color(0xFFE5E9F3), light.surfaceContainerHigh)
        assertEquals(Color(0xFFDCE1EC), light.surfaceContainerHighest)
        val dark = thetaBrandScheme(true)
        assertEquals(Color(0xFF0E1015), dark.surface)
        assertEquals(Color(0xFF13161E), dark.surfaceContainerLowest)
        assertEquals(Color(0xFF1B1F29), dark.surfaceContainerLow)
        assertEquals(Color(0xFF202532), dark.surfaceContainer)
        assertEquals(Color(0xFF272D3C), dark.surfaceContainerHigh)
        assertEquals(Color(0xFF303748), dark.surfaceContainerHighest)
    }

    @Test fun hyperUserBubbleUsesVibrantWhiteTextBlueWithoutChangingBrandPrimary() {
        for (dark in listOf(false, true)) {
            val scheme = hyperBrandScheme(dark)
            val (bubble, foreground) = hyperUserBubbleColors(scheme, dark, dynamic = false)
            assertEquals(Color.White, foreground)
            assertTrue(themeContrast(foreground, bubble) >= 4.7)
            assertEquals(if (dark) Color(0xFF226CE8) else Color(0xFF1466EA), bubble)
        }
        val muted = androidx.compose.material3.lightColorScheme(primary = Color(0xFF4E5E8B))
        val (bubble, foreground) = hyperUserBubbleColors(muted, dark = false, dynamic = true)
        assertEquals(Color.White, foreground)
        assertTrue(themeContrast(foreground, bubble) >= 4.5)
        assertTrue(bubble.blue > bubble.red && bubble.blue > bubble.green)
        assertEquals(brandColor("#0B57D0"), hyperBrandScheme(false).primary)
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
