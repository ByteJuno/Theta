package io.github.bytejuno.thetacore.root

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal enum class RootPermissionCheck { CONFIRMED, DENIED, UNAVAILABLE, FAILED }

/** Advisory last explicit execution observation, never an authorization grant. */
internal object RootRuntime {
    private val readyState = MutableStateFlow(false)
    val readiness = readyState.asStateFlow()
    val rootReady get() = readiness.value
    private val checkingState = MutableStateFlow(false)
    val checking = checkingState.asStateFlow()
    fun tool(context: Context) = HostRootTool(RootBridge(
        SuRootBackend(File(context.noBackupFilesDir, "root-calls")), onRootConfirmed = { readyState.value = it },
    ))

    /** User action only. Keep the guard until RootBridge has joined actual process cleanup. */
    suspend fun checkPermission(context: Context,
        backend: RootBackend = SuRootBackend(File(context.noBackupFilesDir, "root-calls")),
    ): RootPermissionCheck? {
        if (!checkingState.compareAndSet(false, true)) return null
        return try {
            val result = withContext(Dispatchers.IO) {
                RootBridge(backend, onRootConfirmed = { readyState.value = it }).execute("id -u")
            }
            when {
                result.outcome == RootOutcome.COMPLETED && result.exitCode == 0 && result.stdout.trim() == "0" -> RootPermissionCheck.CONFIRMED
                result.outcome == RootOutcome.DENIED -> RootPermissionCheck.DENIED
                result.outcome == RootOutcome.UNAVAILABLE -> RootPermissionCheck.UNAVAILABLE
                else -> RootPermissionCheck.FAILED
            }
        } finally { checkingState.value = false }
    }
}
