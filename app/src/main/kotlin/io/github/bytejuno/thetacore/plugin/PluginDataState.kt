package io.github.bytejuno.thetacore.plugin

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Properties

private val gitName = Regex("[a-zA-Z0-9_.-]{1,100}")
internal val skillCommitId = Regex("[a-f0-9]{40}")
private fun validPart(part: String) = part != "." && part != ".." && gitName.matches(part)
internal fun validSkillPath(path: String) = path.isEmpty() || path.length <= 350 && path.split('/').all(::validPart)
internal fun validSkillRepository(repository: String) =
    repository.split('/').let { it.size == 2 && it.all(::validPart) }

/** A persisted chat skill origin. Also used by the standalone storage fixture, without the importer or SDK. */
internal data class GitHubSkillChoice(val repository: String, val commit: String, val path: String) {
    init {
        require(skillCommitId.matches(commit))
        require(validSkillRepository(repository) && validSkillPath(path))
    }

    val label: String get() = listOf(repository, path).filter { it.isNotEmpty() }.joinToString("/")
    val pluginId: String get() {
        val identity = java.security.MessageDigest.getInstance("SHA-256")
            .digest(label.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        return "skill.github.selected_$identity".also(::checkId)
    }
    val relativeUrl: String get() = listOf(repository, commit, path, "SKILL.md").filter { it.isNotEmpty() }.joinToString("/")
}

/** Separate from code lifecycle/trust/private data. The directory itself reserves the ID forever. */
internal data class PluginDataState(
    val version: Long = 0,
    val sha256: String = "",
    val confirmedSha256: String = "",
    val enabled: Boolean = false,
    val pendingDelete: Boolean = false,
    // Written by the host alongside the confirmed digest, never taken from a ZIP manifest.
    val githubSkill: GitHubSkillChoice? = null,
)

internal class PluginDataStateStore(filesDir: File) {
    private val files = filesDir.canonicalFile
    private val root get() = pluginPath(files, "plugin-data-catalog")

    fun ids(): List<String> {
        if (!root.exists()) return emptyList()
        return (root.listFiles() ?: throw IOException("Cannot list data ownership"))
            .map { it.name }.filter(::validPluginId)
    }

    fun claim(id: String) {
        checkId(id)
        requireNoCodeOwnership(files, id)
        Files.createDirectories(pluginPath(root, id).toPath())
    }

    fun read(id: String): PluginDataState? {
        checkId(id)
        val owner = pluginPath(root, id)
        if (!owner.exists()) return null
        dataRequire(owner.isDirectory, "Invalid data ownership for $id")
        val file = pluginPath(owner, "selection.properties")
        // A reservation without a committed selection never activates a published archive.
        if (!file.exists()) return null
        dataRequire(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() <= 4096, "Invalid data selection")
        val p = Properties()
        try { file.inputStream().use { p.load(it) } } catch (e: IllegalArgumentException) {
            throw IOException("Invalid data selection for $id", e)
        }
        val common = setOf("schema", "version", "sha256", "confirmedSha256", "enabled", "pendingDelete")
        val skill = when (p.getProperty("schema")) {
            "1" -> {
                dataRequire(p.stringPropertyNames() == common, "Invalid data selection fields")
                null
            }
            "2" -> {
                dataRequire(p.stringPropertyNames() == common + setOf("repository", "commit", "path"), "Invalid skill selection fields")
                GitHubSkillChoice(p.getProperty("repository"), p.getProperty("commit"), p.getProperty("path"))
            }
            else -> throw PluginPackageException("Invalid data selection schema")
        }
        fun flag(key: String): Boolean = when (p.getProperty(key)) {
            "true" -> true
            "false" -> false
            else -> throw PluginPackageException("Invalid data $key")
        }
        val version = p.getProperty("version").toLongOrNull()
            ?: throw PluginPackageException("Invalid selected version")
        val state = PluginDataState(version, p.getProperty("sha256"), p.getProperty("confirmedSha256"), flag("enabled"), flag("pendingDelete"), skill)
        validate(id, state)
        return state
    }

    fun write(id: String, state: PluginDataState) {
        validate(id, state)
        claim(id)
        writePluginProperties(pluginPath(root, id), "selection.properties", Properties().apply {
            setProperty("schema", if (state.githubSkill == null) "1" else "2")
            state.githubSkill?.let {
                setProperty("repository", it.repository)
                setProperty("commit", it.commit)
                setProperty("path", it.path)
            }
            setProperty("version", state.version.toString())
            setProperty("sha256", state.sha256)
            setProperty("confirmedSha256", state.confirmedSha256)
            setProperty("enabled", state.enabled.toString())
            setProperty("pendingDelete", state.pendingDelete.toString())
        })
    }

    private fun validate(id: String, state: PluginDataState) {
        state.githubSkill?.let { dataRequire(state.version > 0 && it.pluginId == id, "Invalid skill origin") }
        dataRequire(state.version >= 0, "Invalid data version")
        if (state.version == 0L) {
            dataRequire(state.sha256.isEmpty() && state.confirmedSha256.isEmpty() && !state.enabled, "Invalid uninstalled selection")
        } else {
            dataRequire(Regex("[0-9a-f]{64}").matches(state.sha256) && state.sha256 == state.confirmedSha256, "Missing digest-bound confirmation")
        }
        dataRequire(!state.pendingDelete || !state.enabled, "Deletion cannot be enabled")
    }
}

internal fun requireNoCodeOwnership(files: File, id: String) {
    checkId(id)
    listOf("plugin-trust/$id.signers", "plugin-data/$id", "plugin-state/$id.properties",
        "plugin-updates/$id.properties", "plugin-snapshots/$id").forEach {
        dataRequire(Files.notExists(pluginPath(files.canonicalFile, it).toPath(), NOFOLLOW_LINKS), "Mixed/code ownership isolated: $id")
    }
}

/** Fail closed even for corrupt retained records or an orphan ZIP without a catalog record. */
internal fun hasDataOwnership(files: File, id: String): Boolean {
    checkId(id)
    val base = files.canonicalFile
    if (!Files.notExists(pluginPath(base, "plugin-data-catalog/$id").toPath(), NOFOLLOW_LINKS)) return true
    val dir = pluginPath(base, "plugins/$id")
    if (!dir.exists()) return false
    return (dir.listFiles() ?: throw IOException("Cannot inspect ownership for $id")).any { version ->
        !Files.notExists(pluginPath(version, "plugin.zip").toPath(), NOFOLLOW_LINKS) || version.name.startsWith(".data-")
    }
}

internal fun requireNoDataOwnership(files: File, id: String) {
    dataRequire(!hasDataOwnership(files, id), "Data-owned ID; code action refused: $id")
}
