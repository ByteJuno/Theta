package io.github.bytejuno.thetacore.terminal

import android.content.Context
import io.github.bytejuno.thetacore.root.RootBridge
import io.github.bytejuno.thetacore.root.SuRootBackend
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import java.io.File

/** Process-wide owner for local terminal execution and on-demand Linux rootfs management. */
internal class TerminalRuntime(context: Context) {
    private val app = context.applicationContext
    val linuxEnvironment: LinuxEnvironmentManager = LinuxEnvironmentManager(File(app.filesDir, "linux-env"))
    val executor: HostTerminalExecutor = HostTerminalExecutor(
        defaultWorkingDirProvider = { WorkspaceManager.get(app).rootDir },
        localBackend = PosixProcessGroupBackend(File(app.noBackupFilesDir, "terminal-calls")),
        linuxManager = linuxEnvironment,
        rootBridgeProvider = { RootBridge(SuRootBackend(File(app.noBackupFilesDir, "root-calls"))) },
        shizukuExecutor = AndroidShizukuCommandExecutor(app),
    )

    fun tools(): List<Tool> = terminalBuiltInTools(executor)

    fun setRecoverySuspended(suspended: Boolean) {
        executor.setRecoverySuspended(suspended)
    }

    companion object {
        @Volatile private var instance: TerminalRuntime? = null

        fun get(context: Context): TerminalRuntime = instance ?: synchronized(this) {
            instance ?: TerminalRuntime(context).also { instance = it }
        }
    }
}
