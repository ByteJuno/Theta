package io.github.bytejuno.thetacore.terminal

import android.content.Context
import io.github.bytejuno.thetacore.sdk.TerminalExecRequest
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import io.github.bytejuno.thetacore.workspace.isFolderPickerLocation
import io.github.bytejuno.thetacore.workspace.requireProjectDirectory
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.*

private fun Char.isAliasChar() = isLetterOrDigit() || this in "._-"
internal fun suggestedFolderName(path: String): String = File(path).name.map {
    if (it.isAliasChar()) it else '_'
}.joinToString("").take(48)

internal data class SharedFolder(val name: String, val path: String, val enabled: Boolean = true) {
    val target: String get() = "/shared/$name"
    val directory: File get() = File(path)
    val validName: Boolean get() = name.length in 1..48 && name !in listOf(".", "..") &&
        name.all { it.isAliasChar() }
}

internal enum class FolderIssue { NAME, DUPLICATE, UNAVAILABLE, LIMIT, CHANGED, STORAGE }
internal class FolderException(val issue: FolderIssue) : IllegalStateException(issue.name)

/** Only explicit launches from the terminal page receive these mounts. No plugin or tool defaults. */
internal class ManualTerminalRequest(
    request: TerminalExecRequest,
    val mounts: List<SharedFolder>,
) : TerminalExecRequest by request

internal class SharedFolders(
    private val file: File,
    private val workspace: () -> File,
    private val allowedStorage: () -> List<File>,
) {
    companion object {
        const val LIMIT = 32
        private val lock = Any()
        fun local(context: Context): SharedFolders {
            val app = context.applicationContext
            return SharedFolders(File(app.noBackupFilesDir, "terminal-folders.json"),
                { WorkspaceManager.get(app).config.value.activeRootDir }, {
                    val storage = app.getSystemService(android.os.storage.StorageManager::class.java)
                    storage?.storageVolumes.orEmpty().mapNotNull { it.directory }
                })
        }
    }

    fun roots(): List<File> = (listOf(workspace().canonicalFile) + allowedStorage().mapNotNull {
        runCatching { it.canonicalFile }.getOrNull()
    }).distinct()

    fun available(folder: SharedFolder, roots: List<File> = roots()): Boolean = runCatching {
        val path = requireProjectDirectory(folder.directory).toPath()
        if (!folder.validName || folder.path != folder.path.trim() || folder.path.length > 4096 ||
            folder.path.any { it.isISOControl() } || ':' in folder.directory.toPath().root.relativize(path).toString()) return false
        // The workspace itself already has a dedicated shortcut. Reject storage roots and private app trees.
        if (roots.first().toPath().startsWith(path) || folder.directory in roots) return false
        isFolderPickerLocation(roots, folder.directory)
    }.getOrDefault(false)

    fun read(): List<SharedFolder> = synchronized(lock) {
        if (Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return@synchronized emptyList()
        check(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() <= 1024 * 1024)
        val rows = Json.parseToJsonElement(file.readText()).jsonArray.map { item ->
            val row = item.jsonObject
            SharedFolder(row.getValue("name").jsonPrimitive.content, row.getValue("path").jsonPrimitive.content,
                row.getValue("enabled").jsonPrimitive.boolean)
        }
        check(rows.size <= LIMIT && rows.all { it.validName && it.directory.isAbsolute } &&
            rows.distinctBy { it.name.lowercase() }.size == rows.size && rows.distinctBy { it.path }.size == rows.size)
        rows
    }

    /** Compare the previous row so another open window cannot silently redirect a selection. */
    fun update(old: SharedFolder?, replacement: SharedFolder?): List<SharedFolder> = synchronized(lock) {
        val rows = read().toMutableList()
        if (old != null && !rows.contains(old)) throw FolderException(FolderIssue.CHANGED)
        if (replacement != null) {
            if (!replacement.validName) throw FolderException(FolderIssue.NAME)
            if (old == null && rows.size >= LIMIT) throw FolderException(FolderIssue.LIMIT)
            if (rows.any { it != old && (it.name.equals(replacement.name, true) || it.path == replacement.path) })
                throw FolderException(FolderIssue.DUPLICATE)
            if ((replacement.enabled || old?.path != replacement.path) && !available(replacement))
                throw FolderException(FolderIssue.UNAVAILABLE)
        }
        when {
            replacement == null -> rows.remove(requireNotNull(old))
            old == null -> rows.add(replacement)
            else -> rows[rows.indexOf(old)] = replacement
        }
        val payload = buildJsonArray {
            rows.forEach { row -> add(buildJsonObject {
                put("name", row.name)
                put("path", row.path)
                put("enabled", row.enabled)
            }) }
        }.toString().toByteArray()
        val tmp = File.createTempFile("terminal-folders-", ".tmp", file.parentFile)
        try {
            FileOutputStream(tmp).use { it.write(payload); it.fd.sync() }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
        rows
    }

    fun prepare(request: TerminalExecRequest, directory: File?, selected: SharedFolder?,
        previousMounts: List<SharedFolder>? = null): ManualTerminalRequest = synchronized(lock) {
        val linux = request.mode == TerminalMode.LINUX
        val rows = if (linux || selected != null) read() else emptyList()
        val roots = if (rows.isEmpty()) emptyList() else roots()
        if (selected != null && (selected !in rows || !available(selected, roots) || directory != selected.directory))
            throw FolderException(FolderIssue.CHANGED)
        val mounts = if (!linux) emptyList() else previousMounts ?: rows.filter { it.enabled }
        if (mounts.any { it !in rows || !it.enabled || !available(it, roots) }) throw FolderException(FolderIssue.UNAVAILABLE)
        if (linux && directory != null && !directory.toPath().startsWith(workspace().canonicalFile.toPath()) &&
            sharedLinuxDirectory(directory, mounts) == null) throw FolderException(FolderIssue.CHANGED)
        ManualTerminalRequest(request.inProject(directory), mounts)
    }
}

internal fun sharedLinuxDirectory(workDir: File, mounts: List<SharedFolder>): String? {
    val path = workDir.toPath()
    val source = mounts.filter { path.startsWith(it.directory.toPath()) }.maxByOrNull { it.path.length } ?: return null
    val relative = source.directory.toPath().relativize(path).toString().replace(File.separatorChar, '/')
    return if (relative.isEmpty()) source.target else "${source.target}/$relative"
}
