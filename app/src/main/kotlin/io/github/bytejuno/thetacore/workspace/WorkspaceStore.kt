package io.github.bytejuno.thetacore.workspace

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Snapshot of the host shared workspace directory configuration. */
internal data class WorkspaceConfig(
    val defaultRootPath: String,
    val customRootPath: String? = null,
) {
    val activeRootPath: String get() = customRootPath?.trim()?.takeIf { it.isNotEmpty() } ?: defaultRootPath
    val activeRootDir: File get() = File(activeRootPath)
    val usingCustomRoot: Boolean get() = !customRootPath.isNullOrBlank()
}

internal interface WorkspaceConfigStore {
    fun readCustomRoot(): String?
    fun writeCustomRoot(path: String?)
}

internal class FileWorkspaceConfigStore(private val file: File) : WorkspaceConfigStore {
    override fun readCustomRoot(): String? {
        if (!file.isFile) return null
        return runCatching {
            val obj = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
            obj["customRootPath"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    override fun writeCustomRoot(path: String?) {
        val clean = path?.trim()?.takeIf { it.isNotEmpty() }
        file.parentFile?.mkdirs()
        val payload = buildJsonObject {
            if (clean != null) put("customRootPath", clean)
        }.toString()
        file.writeText(payload, Charsets.UTF_8)
    }
}

/**
 * Process-wide owner for the host shared workspace root.
 *
 * Defaults to `files/workspace/` while allowing user-configured external paths
 * and direct read/write access to any readable/writable path on the device.
 */
internal class WorkspaceManager(
    private val defaultRoot: File,
    private val store: WorkspaceConfigStore,
) {
    private val mutableConfig = MutableStateFlow(
        WorkspaceConfig(
            defaultRootPath = defaultRoot.absolutePath,
            customRootPath = store.readCustomRoot(),
        ),
    )
    val config: StateFlow<WorkspaceConfig> = mutableConfig.asStateFlow()

    val rootDir: File
        get() {
            val dir = mutableConfig.value.activeRootDir
            if (!dir.exists()) runCatching { dir.mkdirs() }
            return dir
        }

    val projects = ProjectDirectories()
    val operations = WorkspaceFileOperations(rootDirProvider = ::rootDir, projects = projects,
        configuredRoot = { mutableConfig.value.activeRootDir })

    fun setCustomRoot(path: String?) {
        val clean = path?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            val target = File(clean)
            require(target.isAbsolute) { "Custom workspace path must be an absolute path: $clean" }
            if (target.exists() && !target.isDirectory) {
                throw IllegalArgumentException("Custom workspace path is not a directory: $clean")
            }
        }
        store.writeCustomRoot(clean)
        mutableConfig.value = WorkspaceConfig(
            defaultRootPath = defaultRoot.absolutePath,
            customRootPath = clean,
        )
    }

    fun resetToDefault() {
        setCustomRoot(null)
    }

    companion object {
        @Volatile private var instance: WorkspaceManager? = null

        fun get(context: Context): WorkspaceManager = instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext
                WorkspaceManager(
                    defaultRoot = File(app.filesDir, "workspace"),
                    store = FileWorkspaceConfigStore(File(app.noBackupFilesDir, "workspace-config.json")),
                )
            }.also { instance = it }
        }
    }
}
