package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class MiuixThemeBridgeTest {
    @Test
    fun materialRolesReachMiuixInBothAppearanceModes() {
        for (dark in listOf(false, true)) {
            val material = thetaBrandScheme(dark).copy(
                primary = Color(0xFF3859A7),
                onPrimary = Color(0xFFFFFFFF),
                primaryContainer = Color(0xFFDCE3FF),
                onPrimaryContainer = Color(0xFF101A42),
                secondary = Color(0xFF7C5260),
                onSecondary = Color(0xFFFFFFFF),
                secondaryContainer = Color(0xFFFFD9E2),
                onSecondaryContainer = Color(0xFF31101C),
                tertiaryContainer = Color(0xFFE2E0A8),
                onTertiaryContainer = Color(0xFF252500),
                background = Color(0xFFF4F0EA),
                onBackground = Color(0xFF211D18),
                surface = Color(0xFFF8F4EE),
                onSurface = Color(0xFF211D18),
                surfaceVariant = Color(0xFFE7DED3),
                onSurfaceVariant = Color(0xFF51473D),
                surfaceContainer = Color(0xFFEFE7DE),
                surfaceContainerHigh = Color(0xFFE5DBD0),
                surfaceContainerHighest = Color(0xFFDCD1C5),
                outline = Color(0xFF73685D),
                outlineVariant = Color(0xFFB9ADA1),
            )

            val miuix = miuixColorsFrom(material, dark)

            assertEquals(material.primary, miuix.primary)
            assertEquals(material.onPrimary, miuix.onPrimary)
            assertEquals(material.primary, miuix.primaryVariant)
            assertEquals(material.onPrimaryContainer, miuix.onPrimaryVariant)
            assertEquals(material.primaryContainer, miuix.primaryContainer)
            assertEquals(material.secondary, miuix.secondary)
            assertEquals(material.onSecondary, miuix.onSecondary)
            assertEquals(material.secondaryContainer, miuix.secondaryVariant)
            assertEquals(material.onSecondaryContainer, miuix.onSecondaryVariant)
            assertEquals(material.secondaryContainer, miuix.secondaryContainer)
            assertEquals(material.onSecondaryContainer, miuix.onSecondaryContainer)
            assertEquals(material.tertiaryContainer, miuix.tertiaryContainer)
            assertEquals(material.onTertiaryContainer, miuix.onTertiaryContainer)
            assertEquals(material.background, miuix.background)
            assertEquals(material.onBackground, miuix.onBackground)
            assertEquals(material.onSurfaceVariant, miuix.onBackgroundVariant)
            assertEquals(material.surface, miuix.surface)
            assertEquals(material.surfaceVariant, miuix.surfaceVariant)
            assertEquals(material.surfaceContainer, miuix.surfaceContainer)
            assertEquals(material.surfaceContainerHigh, miuix.surfaceContainerHigh)
            assertEquals(material.surfaceContainerHighest, miuix.surfaceContainerHighest)
            assertEquals(material.outline, miuix.outline)
            assertEquals(material.outlineVariant.copy(alpha = if (dark) 0.22f else 0.16f), miuix.dividerLine)
            assertEquals(material.primary, miuix.sliderKeyPoint)
            assertEquals(material.onPrimary, miuix.sliderKeyPointForeground)
            assertEquals(material.surfaceContainerHighest, miuix.sliderBackground)
            assertEquals(material.scrim.copy(alpha = if (dark) 0.6f else 0.3f), miuix.windowDimming)
        }
    }
}
