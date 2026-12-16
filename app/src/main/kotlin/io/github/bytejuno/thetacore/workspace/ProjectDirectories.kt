package io.github.bytejuno.thetacore.workspace

import io.github.bytejuno.thetacore.sdk.ToolEnv
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/** Each run owns its working directory even while another conversation is selected. */
internal class ProjectDirectories {
    private data class Key(val sessionId: String, val runId: String)
    private val directories = ConcurrentHashMap<Key, File>()

    fun bind(sessionId: String, runId: String, path: String) {
        require(path.isNotEmpty() && File(path).isAbsolute)
        check(directories.putIfAbsent(Key(sessionId, runId), File(path)) == null)
    }

    fun release(sessionId: String, runId: String) {
        directories.remove(Key(sessionId, runId))
    }

    fun directory(env: ToolEnv): File? {
        if (env.unattended) return null
        val directory = directories[Key(env.sessionId, env.runId)] ?: return null
        return requireProjectDirectory(directory)
    }
}

/** Never recreate a deleted selection or follow a replacement symlink into another project. */
internal fun requireProjectDirectory(directory: File): File {
    require(directory.isAbsolute && directory.canonicalFile == directory && directory.isDirectory && directory.canRead() &&
        generateSequence(directory.toPath()) { it.parent }.none(Files::isSymbolicLink)) {
        "Project folder unavailable. Choose another folder in project settings."
    }
    return directory
}

/** The workspace comes first, followed by storage volumes available to the app. */
internal fun isFolderPickerLocation(roots: List<File>, target: File): Boolean = roots.any { root ->
    val base = root.toPath()
    val child = target.toPath()
    child == base || child.startsWith(base) && (root == roots.first() ||
        !base.relativize(child).getName(0).toString().equals("Android", true))
}
