package io.github.bytejuno.thetacore.plugin

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class PluginLocalePackTest {
    @Test fun catalogIsolatesMalformedOversizedAndAmbiguousFiles() {
        val root = Files.createTempDirectory("locale-catalog").toFile()
        try {
            val catalog = PluginDataCatalog(root, 1)
            val valid = """{"language_title":"Langue"}"""
            val selection = installPromptBundle(catalog, mapOf(
                "locales/fr.json" to valid, "locales/zh-TW.json" to valid,
                "locales/ja.json" to """{"a":1}""", "locales/de.json" to "{",
                "locales/en_US.json" to valid, "locales/it.json" to " ".repeat(128 * 1024 + 1),
                "locales/es.json" to """{"a":"${"a".repeat(2049)}"}""",
                "locales/pt.json" to (0..1024).joinToString(",", "{", "}") { """"k$it":"a"""" },
                "locales/he.json" to valid, "locales/iw.json" to valid,
                "lang/de-AT.json" to valid, "locales/de-at.json" to valid,
            ))
            val errors = mutableListOf<String>()
            val packs = catalog.readLocalePacks(selection, errors::add)
            assertEquals(listOf("fr", "zh-TW"), packs.map { it.locale.toLanguageTag() })
            assertEquals("Langue", packs.first().entries["language_title"])
            assertEquals(8, errors.size)
        } finally { root.deleteRecursively() }
    }

    @Test fun formatGuardPreservesArgumentsIncludingMultiplicity() {
        val host = "%1\$s %2\$d"
        assertTrue(compatibleTranslation(host, "%2\$d %% %1\$s"))
        for (invalid in listOf("%1\$s", "%1\$s %1\$s %2\$d", "%1\$s %2\$s", "%1\$s %2\$999999d", "%1\$s %2\$d %")) {
            assertFalse(invalid, compatibleTranslation(host, invalid))
        }
    }
}
