package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.ui.theme.*
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

internal fun officialThemesArchive() = File(requireNotNull(System.getProperty("theta.officialThemes.archive")))

internal fun installOfficialThemes(catalog: PluginDataCatalog): SelectedPluginData {
    val stage = officialThemesArchive().inputStream().use(catalog::stage)
    return catalog.install(stage, stage.sha256, acknowledged = true)
}

class OfficialThemesTest {
    private val expected = mapOf(
        "warm-paper" to (MessageStyle.EDITORIAL to 1f),
        "emerald-mist" to (MessageStyle.BUBBLE to 1.15f),
        "midnight-ink" to (MessageStyle.COMPACT to 0.85f),
    )

    @Test fun gradleArchivesAreIdenticalAndContainExactlyTheSourcePayload() {
        val archive = officialThemesArchive()
        val repeat = File(requireNotNull(System.getProperty("theta.officialThemes.repeat")))
        assertArrayEquals("Independent Gradle packages must match byte for byte", archive.readBytes(), repeat.readBytes())
        val source = File(requireNotNull(System.getProperty("theta.officialThemes.source")))
        val files = listOf(source.resolve("theta-plugin.json")) + source.resolve("themes").listFiles()!!.toList()
        assertEquals(expected.keys.map { "$it.json" }.toSet(), files.drop(1).map { it.name }.toSet())
        ZipFile(archive).use { zip ->
            val entries = zip.entries().asSequence().toList()
            val payload = entries.filterNot { it.isDirectory }
            assertEquals(files.map { it.relativeTo(source).invariantSeparatorsPath }.toSet(), payload.map { it.name }.toSet())
            assertEquals(1, entries.map { it.time }.distinct().size)
            payload.forEach { entry ->
                assertEquals(java.util.zip.ZipEntry.STORED, entry.method)
                assertArrayEquals(source.resolve(entry.name).readBytes(), zip.getInputStream(entry).use { it.readBytes() })
            }
        }
    }

    @Test fun everySourceThemeParsesAndResolvesBothModesWithHostSafetyColors() = withCatalog { _, catalog ->
        val selected = installOfficialThemes(catalog)
        assertEquals("io.github.bytejuno.themes.official", selected.manifest.id)
        assertEquals(1, selected.manifest.apiLevel)
        assertEquals(listOf("themes"), selected.manifest.provides)
        val source = File(requireNotNull(System.getProperty("theta.officialThemes.source")))
        val result = catalog.readThemes(selected)
        assertEquals(emptyList<String>(), result.errors)
        assertEquals(expected.keys, result.themes.map { it.id }.toSet())
        result.themes.forEach { installed ->
            val path = "themes/${installed.id}.json"
            val bytes = source.resolve(path).readBytes()
            assertTrue(bytes.size <= 16 * 1024)
            val theme = parsePluginTheme(selected, path, bytes)
            assertEquals(installed, theme)
            assertFalse(theme.useDynamicColor)
            val (style, scale) = expected.getValue(theme.id)
            for (dark in listOf(false, true)) {
                val base = thetaBrandScheme(dark)
                val resolved = requireNotNull(resolvePluginTheme(theme, base, dark))
                assertEquals(style, resolved.tokens.messageStyle)
                assertEquals(scale, resolved.tokens.cornerScale)
                assertEquals(base.error, resolved.colors.error)
                assertEquals(base.onError, resolved.colors.onError)
                assertEquals(base.errorContainer, resolved.colors.errorContainer)
                assertEquals(base.onErrorContainer, resolved.colors.onErrorContainer)
                // Keep the easily missed link/action pairs explicit in this sample's contract.
                assertTrue(themeContrast(resolved.colors.primary, resolved.tokens.userBubbleContainer) >= 4.5)
                assertTrue(themeContrast(resolved.colors.primary, resolved.colors.errorContainer) >= 4.5)
            }
        }
    }

    @Test fun actualPackageRequiresConsentAndSurvivesColdRestoreAndDisableEnable() = withCatalog { root, catalog ->
        val unconfirmed = officialThemesArchive().inputStream().use(catalog::stage)
        assertThrows(PluginPackageException::class.java) {
            catalog.install(unconfirmed, unconfirmed.sha256, acknowledged = false)
        }
        assertTrue(catalog.restore { fail(it) }.isEmpty())
        val selected = installOfficialThemes(catalog)
        val restoredCatalog = PluginDataCatalog(root, 1)
        val restored = restoredCatalog.restore { fail(it) }.single()
        assertEquals(selected, restored)
        assertEquals(expected.keys, restoredCatalog.readThemes(restored).themes.map { it.id }.toSet())
        restoredCatalog.setEnabled(selected.manifest.id, false, restored)
        val disabled = PluginDataCatalog(root, 1).restore { fail(it) }.single()
        assertFalse(disabled.active(false))
        assertThrows(PluginPackageException::class.java) { restoredCatalog.readThemes(restored) }
        val enabled = restoredCatalog.setEnabled(selected.manifest.id, true)!!
        assertEquals(expected.keys, restoredCatalog.readThemes(enabled).themes.map { it.id }.toSet())
    }

    private fun withCatalog(block: (File, PluginDataCatalog) -> Unit) {
        val root = Files.createTempDirectory("theta-official-themes").toFile()
        try { block(root, PluginDataCatalog(root, 1)) } finally { root.deleteRecursively() }
    }
}
