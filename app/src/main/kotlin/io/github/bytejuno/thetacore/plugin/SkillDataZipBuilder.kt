package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class SkillBundleEntry(
    val folder: String,
    val skillMarkdown: String,
    val extraDocs: Map<String, String> = emptyMap(),
)

/** Builds deterministic, self-validated Theta Data ZIP packages for Skills. */
internal object SkillDataZipBuilder {
    fun normalizePluginId(prefix: String, raw: String): String {
        val normalizedPrefix = prefix.trim().trim('.').lowercase(Locale.ROOT)
        val rawSlug = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9_]+"), "_")
            .trim('_')
            .take(64)
            .ifEmpty { "custom" }
        val safeSegment = if (rawSlug.first().isDigit()) "s_$rawSlug" else rawSlug
        val id = "$normalizedPrefix.$safeSegment"
        checkId(id)
        return id
    }

    fun normalizeSkillFolder(raw: String): String {
        val normalized = Normalizer.normalize(raw.trim().lowercase(Locale.ROOT), Normalizer.Form.NFC)
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-', '_')
            .take(64)
            .ifEmpty { "skill" }
        return if (RESERVED_SEGMENT.matches(normalized)) "skill-$normalized" else normalized
    }

    private val RESERVED_SEGMENT = Regex("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?")

    fun ensureFrontmatter(markdown: String, fallbackName: String, fallbackDescription: String): String {
        val trimmed = markdown.removePrefix("\uFEFF").replace("\r\n", "\n").trimStart()
        if (trimmed.startsWith("---\n") || trimmed == "---") {
            return trimmed
        }
        val cleanName = fallbackName.replace(Regex("[\\r\\n]+"), " ").trim().take(128).ifEmpty { "Skill" }
        val cleanDesc = fallbackDescription.replace(Regex("[\\r\\n]+"), " ").trim().take(240).ifEmpty { cleanName }
        return buildString {
            append("---\n")
            append("name: ").append(yamlDoubleQuoted(cleanName)).append('\n')
            append("description: ").append(yamlDoubleQuoted(cleanDesc)).append('\n')
            append("---\n\n")
            append(trimmed)
            if (!trimmed.endsWith('\n')) append('\n')
        }
    }

    /** Ensures YAML frontmatter while preserving any Markdown heading/summary already in [markdown]. */
    fun ensureFrontmatterFromMarkdown(markdown: String, fallbackSlug: String): String {
        val trimmed = markdown.removePrefix("\uFEFF").replace("\r\n", "\n").trimStart()
        if (trimmed.startsWith("---\n") || trimmed == "---") return trimmed
        val folder = normalizeSkillFolder(fallbackSlug)
        val probe = runCatching {
            parseDataSkill("skill.probe", "skills/$folder/SKILL.md", trimmed.toByteArray(Charsets.UTF_8))
        }.getOrNull()
        val name = probe?.name?.takeIf { it.isNotBlank() } ?: fallbackSlug
        val desc = probe?.description?.takeIf { it.isNotBlank() } ?: name
        return ensureFrontmatter(trimmed, name, desc)
    }

    fun buildSingleSkillZip(
        pluginId: String,
        packageName: String,
        folder: String,
        skillMarkdown: String,
        versionCode: Long = 1L,
        version: String = "1.0.$versionCode",
        extraDocs: Map<String, String> = emptyMap(),
    ): ByteArray = buildPackageZip(
        pluginId = pluginId,
        packageName = packageName,
        version = version,
        versionCode = versionCode,
        skills = listOf(SkillBundleEntry(normalizeSkillFolder(folder), skillMarkdown, extraDocs)),
    )

    fun buildPackageZip(
        pluginId: String,
        packageName: String,
        version: String,
        versionCode: Long,
        skills: List<SkillBundleEntry>,
        hostApiLevel: Int = THETA_API_LEVEL,
    ): ByteArray {
        checkId(pluginId)
        dataRequire(versionCode >= 1L, "Invalid versionCode")
        dataRequire(skills.isNotEmpty(), "Skill package must contain at least one skill")
        val cleanName = packageName.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(120).ifEmpty { pluginId }
        val cleanVersion = version.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(64).ifEmpty { "1.0.0" }
        val manifestBytes = buildJsonObject {
            put("schema", 1)
            put("type", "data")
            put("id", pluginId)
            put("name", cleanName)
            put("version", cleanVersion)
            put("versionCode", versionCode)
            put("apiLevel", hostApiLevel)
            putJsonArray("provides") { add("skills") }
        }.toString().toByteArray(Charsets.UTF_8)

        val entries = linkedMapOf<String, ByteArray>()
        entries["theta-plugin.json"] = manifestBytes
        val usedFolders = mutableSetOf<String>()
        for (skill in skills) {
            var folder = normalizeSkillFolder(skill.folder)
            var suffix = 2
            while (!usedFolders.add(folder.lowercase(Locale.ROOT))) {
                folder = "${normalizeSkillFolder(skill.folder).take(56)}-$suffix"
                suffix++
            }
            val mainPath = "skills/$folder/SKILL.md"
            val mdBytes = Normalizer.normalize(skill.skillMarkdown.replace("\r\n", "\n"), Normalizer.Form.NFC)
                .toByteArray(Charsets.UTF_8)
            // Verify YAML frontmatter & skill metadata strictly before packaging.
            parseDataSkill(pluginId, mainPath, mdBytes)
            entries[mainPath] = mdBytes

            for ((rawRel, docText) in skill.extraDocs) {
                val rel = Normalizer.normalize(rawRel.trim().trimStart('/'), Normalizer.Form.NFC)
                if (rel.equals("SKILL.md", ignoreCase = true)) continue
                skillLocation("$pluginId/$folder", rel)
                val docPath = "skills/$folder/$rel"
                if (entries.keys.none { it.equals(docPath, ignoreCase = true) }) {
                    entries[docPath] = docText.replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
                }
            }
        }

        val out = ByteArrayOutputStream()
        ZipOutputStream(out, Charsets.UTF_8).use { zip ->
            for ((path, payload) in entries) {
                val entry = ZipEntry(path).apply {
                    method = ZipEntry.DEFLATED
                }
                zip.putNextEntry(entry)
                zip.write(payload)
                zip.closeEntry()
            }
        }
        val bytes = out.toByteArray()
        // Self-verify against the exact host data ZIP security validator.
        validatePluginDataZip(bytes, hostApiLevel, PluginDataLimits())
        return bytes
    }

    private fun yamlDoubleQuoted(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                else -> if (ch >= ' ') append(ch)
            }
        }
        append('"')
    }
}
