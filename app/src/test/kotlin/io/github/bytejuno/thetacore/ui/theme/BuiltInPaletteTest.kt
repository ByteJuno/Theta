package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.datastore.core.CorruptionException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class BuiltInPaletteTest {
    @Test fun generatedPalettesPreserveLegibilityInBothRenderersAndEveryNightMode() {
        for (dark in listOf(false, true)) for (style in UiStyle.entries) {
            val base = thetaBrandScheme(dark)
            for (night in NightSurface.entries) for (accent in Accent.entries) {
                val variations = mutableSetOf<List<Color>>()
                for (variant in PaletteStyle.entries.drop(1)) {
                    val palette = BuiltInPalette(accent, night, variant)
                    val preference = ThemePreference(uiStyle = style, palette = palette)
                    val (c, tokens) = builtInTheme(preference, dark, base)
                    val modes = listOf(style, dark, palette)
                    assertEquals(base.error, c.error)
                    assertEquals(base.errorContainer, c.errorContainer)
                    if (dark && night == NightSurface.BLACK) assertEquals(Color.Black, tokens.canvas)
                    if (variant == PaletteStyle.MONO) {
                        assertEquals(c.primary.red, c.primary.green, .01f)
                        assertEquals(c.primary.red, c.primary.blue, .01f)
                    }
                    variations.add(listOf(c.primary, c.secondary, c.tertiary, c.primaryContainer, c.surfaceContainer))
                    for ((fg, bg) in listOf(c.primary to tokens.canvas, c.primary to tokens.composerContainer,
                        c.onPrimary to c.primary, c.onPrimaryContainer to c.primaryContainer,
                        c.onSecondary to c.secondary, c.onSecondaryContainer to c.secondaryContainer,
                        c.onTertiary to c.tertiary, c.onTertiaryContainer to c.tertiaryContainer,
                        tokens.assistantText to tokens.canvas, tokens.onUserBubble to tokens.userBubbleContainer,
                        c.onSurfaceVariant to tokens.canvas, c.onSurfaceVariant to c.surfaceContainerHighest)) {
                        assertTrue(listOf(modes, fg, bg, themeContrast(fg, bg)).toString(), themeContrast(fg, bg) >= 4.5)
                    }
                }
                assertEquals(listOf(style, dark, night, accent).toString(), PaletteStyle.entries.size - 1, variations.size)
            }
        }
    }

    @Test fun wallpaperStylesUseTheResolvedSeedAndDoNotOverrideTheSavedAccent() {
        val base = thetaBrandScheme(false).copy(primary = Accent.ROSE.day)
        for (variant in PaletteStyle.entries.drop(1)) {
            val preference = ThemePreference(dynamic = true, palette = BuiltInPalette(Accent.ORANGE, style = variant))
            val expected = preference.copy(dynamic = false, palette = preference.palette.copy(accent = Accent.ROSE))
            assertEquals(builtInTheme(expected, false, base).colors.primary, builtInTheme(preference, false, base).colors.primary)
            assertEquals(Accent.ORANGE, preference.palette.accent)
        }
    }

    @Test fun everyPairHasReadableTextAndPreservesErrorColors() {
        for (style in UiStyle.entries) for (dark in listOf(false, true)) {
            val base = thetaBrandScheme(dark)
            val default = if (style == UiStyle.HYPER) hyperBrandScheme(dark) else base
            for (night in NightSurface.entries) for (accent in Accent.entries) {
                val preference = ThemePreference(uiStyle = style, palette = BuiltInPalette(accent, night))
                val (colors, tokens) = builtInTheme(preference, dark, base)
                assertEquals(base.error, colors.error)
                assertEquals(base.errorContainer, colors.errorContainer)
                assertEquals(if (!dark || night == NightSurface.DEFAULT) default.background
                    else if (night == NightSurface.BLACK) Color.Black else Color(0xFF141414), tokens.canvas)
                assertEquals(if (accent == Accent.COBALT) default.primary else if (dark) accent.night else accent.day,
                    colors.primary)
                if (style == UiStyle.HYPER && accent != Accent.COBALT) {
                    assertEquals(colors.onSurface, tokens.onUserBubble)
                    assertTrue(themeContrast(tokens.onUserBubble, tokens.userBubbleContainer) >= 4.5)
                }
                for ((fg, bg) in listOf(colors.primary to tokens.canvas, colors.onPrimary to colors.primary,
                    colors.onPrimaryContainer to colors.primaryContainer, tokens.assistantText to tokens.canvas,
                    tokens.onUserBubble to tokens.userBubbleContainer, colors.onSurfaceVariant to tokens.canvas)) {
                    val contrast = themeContrast(fg, bg)
                    assertTrue(listOf(style, dark, night, accent, fg, bg, contrast).toString(), contrast >= 4.5)
                }
            }
        }
    }

    @Test fun dynamicColorsKeepTheirAccentsAndSupportNightSurfaceOverrides() {
        val base = thetaBrandScheme(true).copy(primary = Color(0xFFDEAEFF))
        for (style in UiStyle.entries) {
            val preference = ThemePreference(dynamic = true, uiStyle = style,
                palette = BuiltInPalette(Accent.ORANGE, NightSurface.BLACK))
            val (colors, tokens) = builtInTheme(preference, true, base)
            assertEquals(Color.Black, tokens.canvas)
            assertEquals(base.primary, colors.primary)
            assertNotEquals(Accent.ORANGE.day, tokens.userBubbleContainer)
        }
    }

    @Test fun legacyPreferencesAndPaletteSurviveBackupAndSwitches() = runBlocking {
        val dir = Files.createTempDirectory("palette-test").toFile()
        try {
            val store = ThemePreferenceStore(dir)
            val file = dir.resolve(ThemePreferenceStore.FILE_NAME)
            file.writeText("""{"mode":"SYSTEM","dynamic":false}""")
            assertEquals(ThemePreference(), store.current())
            val chosen = BuiltInPalette(Accent.TEAL, NightSurface.BLACK, PaletteStyle.FIDELITY)
            store.setPalette(chosen)
            store.setDynamic(true)
            store.setSizes(DisplaySizes(95, 135))
            store.setUiStyle(UiStyle.MATERIAL3)
            val saved = ThemePreference(dynamic = true, sizes = DisplaySizes(95, 135), uiStyle = UiStyle.MATERIAL3,
                palette = chosen)
            assertEquals(saved, ThemePreferenceStore(dir).current())
            val codec = ThemePreferenceSerializer()
            val buffer = Buffer()
            codec.writeTo(saved, buffer)
            assertEquals(saved, codec.readFrom(buffer))
            for (field in listOf(""""accent":false""", """"accent":"not-a-color""", """"nightSurface":null""",
                """"paletteStyle":false""", """"paletteStyle":"UNKNOWN"""")) {
                val bad = Buffer().writeUtf8("""{"mode":"SYSTEM","dynamic":false,$field}""")
                try { codec.readFrom(bad); fail(field) } catch (_: CorruptionException) { }
            }
            store.setDynamic(false)
            assertEquals(saved.copy(dynamic = false), store.current())
            store.setPalette(BuiltInPalette())
            assertFalse(file.readText().contains("accent"))
            assertFalse(file.readText().contains("nightSurface"))
            assertFalse(file.readText().contains("paletteStyle"))
        } finally { dir.deleteRecursively() }
    }
}
