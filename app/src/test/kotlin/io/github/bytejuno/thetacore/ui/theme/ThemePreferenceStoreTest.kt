package io.github.bytejuno.thetacore.ui.theme

import androidx.datastore.core.CorruptionException
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class ThemePreferenceStoreTest {
    @Test fun displaySizesFollowExistingAppearanceAcrossUpdatesAndBackupRoundTrips() = runBlocking {
        val dir = Files.createTempDirectory("scaled-theme").toFile()
        try {
            val store = ThemePreferenceStore(dir)
            val file = dir.resolve(ThemePreferenceStore.FILE_NAME)
            file.writeText("""{"mode":"DARK","dynamic":false,"uiStyle":"MATERIAL3"}""")
            assertEquals(DisplaySizes(), store.current().sizes)
            store.setSizes(DisplaySizes(90, 150))
            store.setDynamic(true)
            val saved = ThemePreference(ThemeMode.DARK, true, null, UiStyle.MATERIAL3, DisplaySizes(90, 150))
            assertEquals(saved, ThemePreferenceStore(dir).current())
            val serializer = ThemePreferenceSerializer()
            val backup = Buffer()
            serializer.writeTo(saved, backup)
            assertEquals(saved, serializer.readFrom(backup))
            for (bad in listOf("0", "121", "99.5", "\"90\"", "null")) {
                val data = Buffer().writeUtf8("""{"mode":"LIGHT","dynamic":false,"interfacePercent":$bad}""")
                try { serializer.readFrom(data); fail("accepted $bad") } catch (_: CorruptionException) {}
            }
            assertTrue(runCatching { DisplaySizes(100, 151) }.isFailure)
            store.setSizes(DisplaySizes())
            assertFalse(file.readText().contains("Percent"))
            assertEquals(saved.copy(sizes = DisplaySizes()), store.current())
        } finally { dir.deleteRecursively() }
    }

    @Test fun hyperBubbleColorPolicyUsesNeutralSurfaceAndReadableInkForStaticAndMutedDynamicPalettes() {
        val muted = androidx.compose.material3.lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF4E5E8B))
        for (dark in listOf(false, true)) {
            val scheme = hyperBrandScheme(dark)
            val static = hyperUserBubbleColors(scheme, dark, dynamic = false)
            assertEquals(scheme.surfaceContainerHigh, static.first)
            assertEquals(scheme.onSurface, static.second)
            assertTrue(themeContrast(static.second, static.first) >= 8.0)
            val dynamic = hyperUserBubbleColors(muted, dark, dynamic = true)
            assertEquals(muted.surfaceContainerHigh, dynamic.first)
            assertEquals(muted.onSurface, dynamic.second)
            assertTrue(themeContrast(dynamic.second, dynamic.first) >= 4.5)
        }
    }

    @Test fun styleReadsBothLegacyFormatsAndSurvivesThemeRevocationAndRecreation() = runBlocking {
        val directory = Files.createTempDirectory("theta-style").toFile()
        try {
            val file = directory.resolve(ThemePreferenceStore.FILE_NAME)
            val store = ThemePreferenceStore(directory)
            file.writeText("""{"mode":"LIGHT","dynamic":true}""")
            assertEquals(ThemePreference(ThemeMode.LIGHT, true), store.current())
            val key = "test.plugin/ocean"
            file.writeText("""{"mode":"DARK","dynamic":false,"themeKey":"$key"}""")
            assertEquals(ThemePreference(ThemeMode.DARK, false, key), store.current())
            for (style in listOf(UiStyle.HYPER, UiStyle.MATERIAL3, UiStyle.HYPER)) {
                store.setUiStyle(style)
                assertEquals(ThemePreference(ThemeMode.DARK, false, key, style), ThemePreferenceStore(directory).current())
                assertEquals(style.name, kotlinx.serialization.json.Json.parseToJsonElement(file.readText())
                    .jsonObject.getValue("uiStyle").jsonPrimitive.content)
            }
            store.clearPluginTheme("test.plugin")
            assertEquals(ThemePreference(ThemeMode.DARK, uiStyle = UiStyle.HYPER), store.current())
            store.setDynamic(true)
            assertEquals(ThemePreference(ThemeMode.DARK, true, uiStyle = UiStyle.HYPER), store.current())
        } finally { directory.deleteRecursively() }
    }

    @Test fun hyperPaletteMeetsTextAndSafetyContrastInBothModes() {
        for (dark in listOf(false, true)) {
            val colors = hyperBrandScheme(dark)
            val host = thetaBrandScheme(dark)
            assertEquals(host.error, colors.error)
            assertEquals(host.errorContainer, colors.errorContainer)
            val surfaces = listOf(colors.background, colors.surface, colors.surfaceVariant, colors.surfaceContainerLowest,
                colors.surfaceContainerLow, colors.surfaceContainer, colors.surfaceContainerHigh, colors.surfaceContainerHighest)
            val pairs = surfaces.flatMap { surface -> listOf(colors.primary, colors.onSurface, colors.onSurfaceVariant,
                colors.error).map { it to surface } } + listOf(colors.onPrimary to colors.primary,
                colors.onPrimaryContainer to colors.primaryContainer, colors.primary to colors.primaryContainer,
                colors.onError to colors.error, colors.onErrorContainer to colors.errorContainer, colors.primary to colors.errorContainer)
            for ((fg, bg) in pairs) assertTrue("dark=$dark fg=$fg bg=$bg ratio=${themeContrast(fg, bg)}", themeContrast(fg, bg) >= 4.5)
        }
    }

    @Test fun repeatedExplicitChoiceInvalidatesOnlyOlderFallbacksAcrossStoreOwners() = runBlocking {
        val root = Files.createTempDirectory("theta-theme-fallback-generation").toFile()
        try {
            val first = ThemePreferenceStore(root)
            val second = ThemePreferenceStore(root)
            val key = "test.prompts/ocean"
            first.setTheme(key)
            val old = first.updates.first()
            assertEquals(old.preference, second.current())
            assertEquals(old.revision, second.updates.first().revision)
            second.setTheme(key)
            val fresh = second.updates.first()
            assertEquals(old.preference, fresh.preference)
            assertTrue(fresh.revision > old.revision)
            first.clearUnavailableTheme(key, old.revision)
            assertEquals(key, second.current().themeKey)
            assertEquals(fresh, first.updates.first())
            first.clearUnavailableTheme(key, fresh.revision)
            assertEquals(ThemePreference(dynamic = false), second.current())
            assertTrue(second.updates.first().themeUnavailable)
        } finally { root.deleteRecursively() }
    }

    @Test fun lifecycleRevocationPreservesNewerChoicesAndPublishesOnlyDurableFallback() = runBlocking {
        val root = Files.createTempDirectory("theta-theme-revocation").toFile()
        var failMove = false
        val fileSystem = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failMove) throw IOException("Preference replacement unavailable")
                super.atomicMove(source, target)
            }
        }
        try {
            val store = ThemePreferenceStore(root, fileSystem = fileSystem)
            store.setMode(ThemeMode.DARK)
            store.setTheme("old.plugin/ocean")
            failMove = true
            try { store.clearPluginTheme("old.plugin"); fail("Revocation must report the IO failure") }
            catch (_: IOException) { }
            assertEquals("old.plugin/ocean", store.updates.first().preference.themeKey)
            assertEquals("old.plugin/ocean", ThemePreferenceStore(root).current().themeKey)
            failMove = false
            store.clearPluginTheme("old.plugin")
            val brand = ThemePreference(ThemeMode.DARK, false)
            assertEquals(brand, store.updates.first().preference)
            assertTrue(store.updates.first().themeUnavailable)
            assertEquals(brand, ThemePreferenceSerializer().readFrom(Buffer().write(root.resolve(ThemePreferenceStore.FILE_NAME).readBytes())))

            store.setTheme("new.plugin/forest")
            store.clearPluginTheme("old.plugin")
            store.clearUnavailableTheme("old.plugin/ocean")
            store.retainPluginThemes(setOf("new.plugin"))
            assertEquals("new.plugin/forest", store.current().themeKey)
            assertFalse(store.updates.first().themeUnavailable)
            store.retainPluginThemes(emptySet())
            assertEquals(brand, ThemePreferenceStore(root).current())
            store.setDynamic(true)
            store.clearPluginTheme("old.plugin")
            assertEquals(ThemePreference(ThemeMode.DARK, true), store.current())
        } finally { root.deleteRecursively() }
    }

    @Test fun modesAndPaletteRoundTripThroughDiskAndWrapperRecreation() = runBlocking {
        val root = Files.createTempDirectory("theta-theme").toFile()
        val store = ThemePreferenceStore(root)
        assertEquals(ThemePreference(), store.current())
        for (mode in ThemeMode.entries) for (dynamic in listOf(false, true)) {
            store.setMode(mode); store.setDynamic(dynamic)
            val expected = ThemePreference(mode, dynamic)
            assertEquals(expected, ThemePreferenceStore(root).current())
            assertEquals(expected, ThemePreferenceSerializer().readFrom(Buffer().write(root.resolve(ThemePreferenceStore.FILE_NAME).readBytes())))
        }
    }

    @Test fun corruptFileIsAtomicallyReplacedWithSafeDefaults() = runBlocking {
        for (invalid in listOf("broken", "x".repeat(4097), """{"mode":"MIDNIGHT","dynamic":true}""",
            """{"mode":"DARK","dynamic":"true"}""", """{"mode":"DARK"}""", """{"mode":"DARK","dynamic":true,"uiStyle":null}""",
            """{"mode":"DARK","dynamic":true,"uiStyle":1}""", """{"mode":"DARK","dynamic":true,"uiStyle":"UNKNOWN"}""",
            """{"mode":"DARK","dynamic":true,"extra":false}""")) {
            val root = Files.createTempDirectory("theta-theme-corruption").toFile()
            val file = root.resolve(ThemePreferenceStore.FILE_NAME)
            try { ThemePreferenceSerializer().readFrom(Buffer().writeUtf8(invalid)); fail("Expected corruption") }
            catch (_: CorruptionException) { }
            file.writeText(invalid)
            assertEquals(ThemePreference(), ThemePreferenceStore(root, legacyDynamic = false).current())
            assertEquals(ThemePreference(), ThemePreferenceSerializer().readFrom(Buffer().write(file.readBytes())))
        }
    }

    @Test fun legacyDynamicChoiceIsUsedOnlyBeforeANewFileExists() = runBlocking {
        val root = Files.createTempDirectory("theta-theme-legacy").toFile()
        val store = ThemePreferenceStore(root, legacyDynamic = false)
        assertFalse(store.current().dynamic)
        store.setMode(ThemeMode.DARK)
        assertEquals(ThemePreference(ThemeMode.DARK, false), ThemePreferenceStore(root, true).current())
        val persisted = ThemePreferenceSerializer(true).readFrom(Buffer().write(root.resolve(ThemePreferenceStore.FILE_NAME).readBytes()))
        assertEquals(ThemePreference(ThemeMode.DARK, false), persisted)
    }

    @Test fun concurrentUpdatesReplaceCompleteFilesWithoutLosingOtherFields() = runBlocking {
        val root = Files.createTempDirectory("theta-theme-atomic").toFile()
        var replacements = 0
        val fileSystem = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                // Observe at the actual replacement boundary with no competing Windows handle.
                val candidate = runBlocking { ThemePreferenceSerializer().readFrom(Buffer().write(Files.readAllBytes(source.toNioPath()))) }
                if (Files.exists(target.toNioPath())) runBlocking {
                    ThemePreferenceSerializer().readFrom(Buffer().write(Files.readAllBytes(target.toNioPath())))
                }
                super.atomicMove(source, target)
                val replaced = runBlocking { ThemePreferenceSerializer().readFrom(Buffer().write(Files.readAllBytes(target.toNioPath()))) }
                assertEquals(candidate, replaced)
                replacements++
            }
        }
        val store = ThemePreferenceStore(root, fileSystem = fileSystem)
        store.setMode(ThemeMode.LIGHT)
        coroutineScope {
            launch(Dispatchers.IO) { repeat(10) { store.setMode(ThemeMode.DARK) } }
            launch(Dispatchers.IO) { repeat(10) { store.setDynamic(false) } }
        }
        assertTrue(replacements >= 3)
        assertEquals(ThemePreference(ThemeMode.DARK, false), store.current())
    }

    @Test fun failedAtomicReplacementKeepsPreviousDiskAndMemoryValueAndCanRetry() = runBlocking {
        val root = Files.createTempDirectory("theta-theme-write-failure").toFile()
        var failReplace = false
        val failure = IOException("replacement unavailable")
        val fileSystem = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failReplace) throw failure
                super.atomicMove(source, target)
            }
        }
        val store = ThemePreferenceStore(root, fileSystem = fileSystem)
        store.setMode(ThemeMode.LIGHT)
        failReplace = true
        try { store.setMode(ThemeMode.DARK); fail("Expected write failure") }
        catch (actual: IOException) {
            assertEquals(failure.message, actual.message)
            assertTrue(generateSequence<Throwable>(actual) { it.cause }.any { it === failure })
        }
        assertEquals(ThemeMode.LIGHT, store.current().mode)
        val file = root.resolve(ThemePreferenceStore.FILE_NAME)
        assertEquals(ThemeMode.LIGHT, ThemePreferenceSerializer().readFrom(Buffer().write(file.readBytes())).mode)
        failReplace = false
        store.setMode(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, ThemePreferenceSerializer().readFrom(Buffer().write(file.readBytes())).mode)
    }

    @Test fun ioFailureIsNotClassifiedAsCorruption() = runBlocking {
        val failure = IOException("unavailable")
        val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long = throw failure
            override fun timeout() = Timeout.NONE
            override fun close() = Unit
        }.buffer()
        try { ThemePreferenceSerializer().readFrom(source); fail("Expected read failure") }
        catch (actual: IOException) { assertSame(failure, actual); assertFalse(actual is CorruptionException) }
    }

    @Test fun explicitModeOverridesSystemWhileSystemModeTracksIt() {
        assertTrue(ThemePreference().isDark(true))
        assertFalse(ThemePreference().isDark(false))
        assertTrue(ThemePreference(ThemeMode.DARK).isDark(false))
        assertFalse(ThemePreference(ThemeMode.LIGHT).isDark(true))
    }

    @Test fun enableBlurDefaultsTrueOmitsDefaultAndRejectsInvalidValues() = runBlocking {
        val dir = Files.createTempDirectory("theta-blur-pref").toFile()
        try {
            val file = dir.resolve(ThemePreferenceStore.FILE_NAME)
            val store = ThemePreferenceStore(dir)
            assertTrue(store.current().enableBlur)
            assertTrue(store.peekSync().enableBlur)
            store.setMode(ThemeMode.DARK)
            assertFalse(file.readText().contains("enableBlur"))
            store.setEnableBlur(false)
            assertFalse(store.current().enableBlur)
            assertFalse(ThemePreferenceStore(dir).current().enableBlur)
            assertFalse(ThemePreferenceStore(dir).peekSync().enableBlur)
            val serializer = ThemePreferenceSerializer()
            val saved = store.current()
            val buf = Buffer()
            serializer.writeTo(saved, buf)
            assertEquals(saved, serializer.readFrom(buf))
            assertTrue(file.readText().contains(""""enableBlur":false"""))
            for (bad in listOf(""""false"""", "1", "null")) {
                val data = Buffer().writeUtf8("""{"mode":"DARK","dynamic":false,"enableBlur":$bad}""")
                try { serializer.readFrom(data); fail("accepted $bad") } catch (_: CorruptionException) {}
            }
            store.setEnableBlur(true)
            assertTrue(store.current().enableBlur)
            assertFalse(file.readText().contains("enableBlur"))
        } finally { dir.deleteRecursively() }
    }
}
