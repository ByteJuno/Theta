package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.datastore.core.CorruptionException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class BuiltInPaletteTest {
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
                    else if (night == NightSurface.BLACK) Color.Black else Color(0xFF121316), tokens.canvas)
                assertEquals(if (accent == Accent.COBALT) default.primary else if (dark) accent.night else accent.day,
                    colors.primary)
                if (style == UiStyle.HYPER && accent != Accent.COBALT) assertEquals(accent.day, tokens.userBubbleContainer)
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
            val chosen = BuiltInPalette(Accent.TEAL, NightSurface.BLACK)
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
            for (field in listOf(""""accent":false""", """"accent":"not-a-color""", """"nightSurface":null""")) {
                val bad = Buffer().writeUtf8("""{"mode":"SYSTEM","dynamic":false,$field}""")
                try { codec.readFrom(bad); fail(field) } catch (_: CorruptionException) { }
            }
            store.setDynamic(false)
            assertEquals(saved.copy(dynamic = false), store.current())
            store.setPalette(BuiltInPalette())
            assertFalse(file.readText().contains("accent"))
            assertFalse(file.readText().contains("nightSurface"))
        } finally { dir.deleteRecursively() }
    }
}
