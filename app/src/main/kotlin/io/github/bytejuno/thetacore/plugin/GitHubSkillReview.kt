package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import java.security.MessageDigest

internal class SkillUpdateConflict : IllegalStateException("Review the installed skill in Plugins.")

/** Only an active, host-attributed chat installation is eligible. A matching package ID alone is insufficient. */
internal fun List<ManagedDataRecord>.selectedSkill(choice: GitHubSkillChoice): SelectedPluginData? {
    val id = choice.pluginId
    val record = singleOrNull { it.id == id } ?: return null
    val selected = record.page?.takeIf { it.active }?.selection ?: throw SkillUpdateConflict()
    val origin = selected.state.githubSkill ?: throw SkillUpdateConflict()
    if (origin.repository != choice.repository || origin.path != choice.path ||
        selected.manifest.provides != listOf("skills") || selected.state.version == Long.MAX_VALUE
    ) throw SkillUpdateConflict()
    return selected
}

internal class PreviousSkill(val selection: SelectedPluginData, val documents: Map<String, String>)

private fun GitHubSkillChoice.documents(entries: Map<String, ByteArray>): Map<String, String> {
    val folder = SkillDataZipBuilder.normalizeSkillFolder(label.substringAfterLast('/'))
    val prefix = "skills/$folder/"
    val documents = entries.filterKeys { it != "theta-plugin.json" }.mapKeys { (path, _) ->
        dataRequire(path.startsWith(prefix), "Unexpected resource in chat skill")
        path.removePrefix(prefix).also { skillLocation("$pluginId/$folder", it) }
    }.mapValues { dataUtf8(it.value) }
    dataRequire("SKILL.md" in documents && documents.size <= MAX_SELECTED_SKILL_DOCUMENTS + 1, "Invalid skill document set")
    return documents
}

internal fun PluginDataCatalog.previousSkill(selected: SelectedPluginData): PreviousSkill {
    val origin = checkNotNull(selected.state.githubSkill)
    return PreviousSkill(selected, origin.documents(readEntries(selected) { true }))
}

/** One immutable comparison. Only the exact archive from this preview may be installed. */
internal class GitHubSkillReview(
    override val choice: GitHubSkillChoice,
    val previous: PreviousSkill?,
    val preview: ImportedSkillPreview,
) : SkillInstallReview {
    val digest: String = MessageDigest.getInstance("SHA-256").digest(preview.zipBytes)
        .joinToString("") { "%02x".format(it) }
    val documents: Map<String, String>
    val changes: List<String>
    val unchanged get() = previous != null && changes.isEmpty()

    init {
        val entries = mutableMapOf<String, ByteArray>()
        val manifest = validatePluginDataZip(preview.zipBytes, THETA_API_LEVEL, PluginDataLimits()) { path, bytes ->
            entries[path] = bytes
        }.manifest
        val old = previous?.selection
        val origin = old?.state?.githubSkill
        dataRequire(old == null || (origin?.repository == choice.repository && origin.path == choice.path &&
            old.manifest.id == choice.pluginId && old.active(false)), "Unrelated skill selection")
        dataRequire(manifest.id == choice.pluginId && manifest.id == preview.pluginId &&
            manifest.versionCode == preview.versionCode && preview.versionCode == (old?.state?.version ?: 0L) + 1L &&
            manifest.provides == listOf("skills") && manifest.declares.isEmpty(), "Unexpected skill package")
        documents = choice.documents(entries)
        dataRequire(preview.reviewMarkdown == documents["SKILL.md"] &&
            preview.reviewDocuments == documents - "SKILL.md", "Skill preview changed")
        val before = previous?.documents.orEmpty()
        changes = (documents.keys + before.keys).filter { documents[it] != before[it] }.sorted()
        if (origin == choice && changes.isNotEmpty()) throw SkillUpdateConflict()
    }

    override fun checkTarget(stage: StagedPluginData, current: PluginDataState?): SelectedPluginData? {
        val installed = current?.takeIf { it.version > 0 }
        if (installed != previous?.selection?.state || unchanged || stage.sha256 != digest ||
            stage.manifest.id != choice.pluginId || stage.manifest.versionCode != preview.versionCode
        ) throw SkillUpdateConflict()
        return previous?.selection
    }
}
