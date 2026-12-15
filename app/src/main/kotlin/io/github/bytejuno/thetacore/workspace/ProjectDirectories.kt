package io.github.bytejuno.thetacore.workspace

import io.github.bytejuno.thetacore.sdk.ToolEnv
import java.io.File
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
    require(directory.isAbsolute && directory.canonicalFile == directory && directory.isDirectory && directory.canRead()) {
        "Project folder unavailable. Choose another folder in project settings."
    }
    return directory
}
