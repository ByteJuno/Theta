package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandContrastTest {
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
