package io.github.bytejuno.thetacore.plugin.script

import android.content.Context
import io.github.bytejuno.thetacore.plugin.FrozenToolCatalog
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.terminal.TerminalRuntime
import io.github.bytejuno.thetacore.workspace.WorkspaceManager

/** Process-wide owner for compilation-free script ZIP packages and local hot-reload scripts. */
internal class ScriptRuntime(context: Context) {
    private val app = context.applicationContext
    @Volatile private var recoverySuspended = false
    private val terminalRuntime = TerminalRuntime.get(app)
    private val workspaceManager = WorkspaceManager.get(app)

    val runner: ScriptSubprocessRunner = ScriptSubprocessRunner(
        terminalBridge = terminalRuntime.executor,
        linuxManager = terminalRuntime.linuxEnvironment,
        workspaceDirProvider = { workspaceManager.rootDir },
        recoverySuspendedProvider = { recoverySuspended },
    )

    val manager: ScriptPluginManager = ScriptPluginManager(
        filesDir = app.filesDir,
        workspaceDirProvider = { workspaceManager.rootDir },
        runner = runner,
    )

    fun attachCatalog(catalog: FrozenToolCatalog) {
        manager.attachCatalog(catalog)
    }

    fun setRecoverySuspended(suspended: Boolean) {
        recoverySuspended = suspended
        manager.setRecoverySuspended(suspended)
    }

    fun tools(): List<Tool> = scriptSelfBuiltInTools(manager)

    companion object {
        @Volatile private var instance: ScriptRuntime? = null

        fun get(context: Context): ScriptRuntime = instance ?: synchronized(this) {
            instance ?: ScriptRuntime(context).also { instance = it }
        }
    }
}
