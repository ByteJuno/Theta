package io.github.bytejuno.thetacore.root

import android.content.Context
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

internal enum class RootPermissionCheck { CONFIRMED, DENIED, UNAVAILABLE, FAILED, TIMED_OUT, CANCELLED }

/** Logical result and process ownership are independent, and survive page recreation. */
internal data class RootPermissionState(val inFlight: Boolean = false, val result: RootPermissionCheck? = null) {
    val checking get() = inFlight && result == null
    val cleanupPending get() = inFlight && result != null
}

/** Advisory last explicit execution observation, never an authorization grant. */
internal object RootRuntime {
    private val readyState = MutableStateFlow(false)
    val readiness = readyState.asStateFlow()
    val rootReady get() = readiness.value
    fun markUnavailable() { readyState.value = false }
    private val screenConfirmation = ScreenRootConfirmation(RootIdentityCheck()::check)
    fun hasPreviousConfirmation(context: Context): Boolean = screenConfirmation.hasMarker(context.noBackupFilesDir)
    suspend fun confirmForScreen(context: Context, permitted: suspend () -> Boolean) =
        screenConfirmation.confirm(context.noBackupFilesDir, { rootReady }, { readyState.value = true }, permitted)

    private fun explicitResult(context: Context, confirmed: Boolean) {
        screenConfirmation.record(context.noBackupFilesDir, confirmed) { readyState.value = it }
    }
    private val permissionState = MutableStateFlow(RootPermissionState())
    val permissionCheck = permissionState.asStateFlow()
    fun tool(context: Context) = HostRootTool(RootBridge(
        SuRootBackend(File(context.noBackupFilesDir, "root-calls")), onRootConfirmed = { explicitResult(context, it) },
    ))

    /** User action only. Keep the guard until RootBridge has joined actual process cleanup. */
    suspend fun checkPermission(context: Context,
        backend: RootBackend = SuRootBackend(File(context.noBackupFilesDir, "root-calls")),
    ): RootPermissionCheck? = executePermissionCommand(context, backend, "id -u") { it.stdout.trim() == "0" }

    suspend fun grantAccessibilityEnhancement(context: Context,
        backend: RootBackend = SuRootBackend(File(context.noBackupFilesDir, "root-calls")),
        timeoutMs: Long = 30_000,
    ): RootPermissionCheck? = executePermissionCommand(context, backend,
        io.github.bytejuno.thetacore.screen.accessibilityGrantCommand(context.packageName), timeoutMs) {
        io.github.bytejuno.thetacore.screen.hasWriteSecureSettings(context)
    }

    private suspend fun executePermissionCommand(context: Context, backend: RootBackend,
        command: String, timeoutMs: Long = 30_000, confirmed: (RootResult) -> Boolean,
    ): RootPermissionCheck? {
        val previous = permissionState.value
        if (previous.inFlight || !permissionState.compareAndSet(previous, RootPermissionState(inFlight = true))) return null
        var cleanupConfirmed = true // No process exists until start returns one.
        return try {
            val result = withContext(Dispatchers.IO) {
                RootBridge(RootBackend { command -> backend.start(command).also { cleanupConfirmed = false } },
                    onCleanupPending = { outcome ->
                        readyState.value = false
                        permissionState.update { it.copy(result = when (outcome) {
                            RootOutcome.TIMED_OUT -> RootPermissionCheck.TIMED_OUT
                            RootOutcome.CANCELLED -> RootPermissionCheck.CANCELLED
                            else -> RootPermissionCheck.FAILED
                        }) }
                    },
                    onCleanupComplete = { cleanupConfirmed = true },
                ).execute(command, timeoutMs)
            }
            val answer = when {
                result.outcome == RootOutcome.COMPLETED && result.exitCode == 0 && confirmed(result) -> RootPermissionCheck.CONFIRMED
                result.outcome == RootOutcome.DENIED -> RootPermissionCheck.DENIED
                result.outcome == RootOutcome.UNAVAILABLE -> RootPermissionCheck.UNAVAILABLE
                result.outcome == RootOutcome.TIMED_OUT -> RootPermissionCheck.TIMED_OUT
                result.outcome == RootOutcome.CANCELLED -> RootPermissionCheck.CANCELLED
                else -> RootPermissionCheck.FAILED
            }
            withContext(Dispatchers.IO) { explicitResult(context, answer == RootPermissionCheck.CONFIRMED) }
            permissionState.update { it.copy(result = answer) }
            answer
        } catch (cancelled: CancellationException) {
            permissionState.update { it.copy(result = it.result ?: RootPermissionCheck.CANCELLED) }
            throw cancelled
        } catch (_: Exception) {
            readyState.value = false
            permissionState.update { it.copy(result = it.result ?: RootPermissionCheck.FAILED) }
            permissionState.value.result
        } finally {
            // Even an unexpected cleanup failure cannot release an unconfirmed process.
            permissionState.update { it.copy(inFlight = !cleanupConfirmed) }
        }
    }
}
