package io.github.bytejuno.thetacore.terminal

import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolRisk

/** Launch route, not a claim about the UID a command eventually runs as. */
internal enum class TerminalBackend { ANDROID_SHELL, ROOT_SHELL, SHIZUKU, ROOT_CHROOT, PROOT }

internal val TerminalStartSpec.backend: TerminalBackend get() = when {
    privileged -> TerminalBackend.ROOT_CHROOT
    mode == TerminalMode.LINUX -> TerminalBackend.PROOT
    else -> TerminalBackend.ANDROID_SHELL
}

internal class TerminalAdmissionDenied(message: String) : IllegalStateException(message)

/** Per tool invocation. Never share approval or infer a running session's route from current settings. */
internal class TerminalToolPlan(private val env: ToolEnv) {
    var backend: TerminalBackend? = null
        private set

    fun select(value: TerminalBackend) { backend = value }

    private suspend fun approve(summary: String, risk: ToolRisk) {
        if (!env.requestApproval(summary, risk)) throw TerminalAdmissionDenied("Terminal approval denied: $summary")
    }

    suspend fun prepare(mode: TerminalMode) {
        when (mode) {
            TerminalMode.SHELL -> select(TerminalBackend.ANDROID_SHELL)
            TerminalMode.ROOT -> {
                approve("Run terminal command via Android Root shell", ToolRisk.ROOT)
                select(TerminalBackend.ROOT_SHELL)
            }
            TerminalMode.SHIZUKU -> {
                approve("Run terminal command via Shizuku", ToolRisk.DEVICE_CONTROL)
                select(TerminalBackend.SHIZUKU)
            }
            TerminalMode.LINUX -> Unit // Resolved once inside the container lease.
        }
    }

    suspend fun approveLinuxRoot(mode: LinuxRuntimeMode) {
        approve("Check Root and allow Linux chroot launch (${mode.name})", ToolRisk.ROOT)
    }

    suspend fun prepareWrite(route: TerminalBackend) {
        if (route == TerminalBackend.ROOT_CHROOT) approve("Write to Root chroot terminal session", ToolRisk.ROOT)
        select(route)
    }
}
