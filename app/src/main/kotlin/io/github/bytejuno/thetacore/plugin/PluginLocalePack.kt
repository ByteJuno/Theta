package io.github.bytejuno.thetacore.plugin

import java.util.Locale
import kotlinx.serialization.json.JsonPrimitive

internal val ManagedPluginData.providesLocales: Boolean
    get() = active && "locales" in selection.manifest.provides

internal data class PluginLocalePack(
    val selection: SelectedPluginData,
    val locale: Locale,
    val entries: Map<String, String>,
) {
    val key = "${selection.manifest.id}/${selection.state.sha256}/${locale.toLanguageTag()}"
}

internal fun PluginDataCatalog.readLocalePacks(selection: SelectedPluginData, report: (String) -> Unit): List<PluginLocalePack> {
    val packs = readEntries(selection) { it.startsWith("locales/") || it.startsWith("lang/") }.mapNotNull { (path, bytes) ->
        try {
            parseLocalePack(selection, path, bytes)
        } catch (error: PluginPackageException) {
            report("${selection.manifest.id}/$path: ${error.message}")
            null
        }
    }
    return packs.groupBy { it.key }.values.mapNotNull { matches ->
        if (matches.size == 1) matches.single() else {
            report("Ambiguous language tag: ${matches.first().key}")
            null
        }
    }
}

internal fun parseLocalePack(selection: SelectedPluginData, path: String, bytes: ByteArray): PluginLocalePack {
    dataRequire(bytes.size <= 128 * 1024, "Language file exceeds 128 KiB")
    val tag = path.substringAfter('/').removeSuffix(".json")
    val locale = try { Locale.Builder().setLanguageTag(tag).build() }
    catch (_: java.util.IllformedLocaleException) { throw PluginPackageException("Invalid language tag") }
    dataRequire(tag.isNotBlank(), "Missing language")
    val json = dataJson(bytes)
    dataRequire(json.size in 1..1024, "Invalid language entry count")
    val entries = json.mapValues { (key, value) ->
        dataRequire(key.length <= 128 && resourceName.matches(key), "Invalid resource key")
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw PluginPackageException("Language entry must be a string")
        dataRequire(text.isNotBlank() && text.length <= 2048, "Invalid translation length")
        text
    }
    return PluginLocalePack(selection, locale, entries)
}

private val resourceName = Regex("[a-z][a-z0-9_]*")

// Only the indexed conversions used by host resources and literal %% are admitted.
// Flags, widths, and precisions could change argument compatibility or allocate unbounded output.
private val placeholder = Regex("""%(?:%|[1-9][0-9]*\$[sd])""")

private fun signature(text: String): List<String>? {
    val tokens = mutableListOf<String>()
    var percent = text.indexOf('%')
    while (percent >= 0) {
        val match = placeholder.matchAt(text, percent) ?: return null
        if (match.value != "%%") tokens += match.value
        percent = text.indexOf('%', match.range.last + 1)
    }
    return tokens.sorted()
}

internal fun compatibleTranslation(original: String, translation: String): Boolean {
    val expected = signature(original) ?: return false
    return signature(translation) == expected
}
