package io.github.bytejuno.thetacore.overlay

import android.app.Application
import io.github.bytejuno.thetacore.ui.theme.Accent
import io.github.bytejuno.thetacore.ui.theme.BuiltInPalette
import io.github.bytejuno.thetacore.ui.theme.ThemeMode
import io.github.bytejuno.thetacore.ui.theme.ThemePreference
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class OverlayThemePaletteTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test
    fun overlayPaletteFollowsForcedThemeModeAccentAndUiStyle() {
        val lightHyper = overlayThemePaletteFor(
            app,
            ThemePreference(
                mode = ThemeMode.LIGHT,
                uiStyle = UiStyle.HYPER,
                palette = BuiltInPalette(accent = Accent.COBALT),
            ),
        )
        val darkHyper = overlayThemePaletteFor(
            app,
            ThemePreference(
                mode = ThemeMode.DARK,
                uiStyle = UiStyle.HYPER,
                palette = BuiltInPalette(accent = Accent.COBALT),
            ),
        )
        val lightMaterial = overlayThemePaletteFor(
            app,
            ThemePreference(
                mode = ThemeMode.LIGHT,
                uiStyle = UiStyle.MATERIAL3,
                palette = BuiltInPalette(accent = Accent.COBALT),
            ),
        )
        val lightGreen = overlayThemePaletteFor(
            app,
            ThemePreference(
                mode = ThemeMode.LIGHT,
                uiStyle = UiStyle.HYPER,
                palette = BuiltInPalette(accent = Accent.GREEN),
            ),
        )

        assertFalse(lightHyper.dark)
        assertTrue(darkHyper.dark)
        assertTrue(lightHyper.hyper)
        assertFalse(lightMaterial.hyper)
        assertNotEquals(lightHyper.surface, darkHyper.surface)
        assertNotEquals(lightHyper.onSurface, darkHyper.onSurface)
        assertNotEquals(lightHyper.primary, lightGreen.primary)
        assertEquals(io.github.bytejuno.thetacore.ui.theme.Corner.CARD.hyper, lightHyper.cardCornerDp)
        assertEquals(io.github.bytejuno.thetacore.ui.theme.Corner.CARD.material, lightMaterial.cardCornerDp)
    }
}
