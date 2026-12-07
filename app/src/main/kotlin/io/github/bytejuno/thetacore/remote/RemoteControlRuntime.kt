package io.github.bytejuno.thetacore.remote

import android.content.Context
import io.github.bytejuno.thetacore.ThetaApplication
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RemoteControlUiState(
    val config: RemoteControlConfig = RemoteControlConfig(),
    val running: Boolean = false,
    val boundPort: Int = -1,
    val lanIp: String? = null,
    val recoverySuspended: Boolean = false,
    val lastError: String? = null,
) {
    val mcpUrl: String get() = config.mcpEndpointUrl(lanIp)
}

/**
 * Process-wide owner for bidirectional external control (HTTP+SSE API, built-in MCP Server,
 * and Android Intent/Broadcast control) with automatic crash-recovery suspension.
 */
internal class RemoteControlRuntime(
    private val store: RemoteControlConfigStore,
    private val backend: RemoteControlBackend,
    private val lanIpDetector: () -> String? = ::detectLocalLanIpv4,
) {
    private val lock = Any()
    @Volatile private var recoverySuspended: Boolean = false

    private val mutableState = MutableStateFlow(
        RemoteControlUiState(
            config = store.read(),
            lanIp = lanIpDetector(),
        ),
    )
    val state: StateFlow<RemoteControlUiState> = mutableState.asStateFlow()

    val server: RemoteControlServer = RemoteControlServer(
        backend = backend,
        bearerTokenProvider = { mutableState.value.config.bearerToken },
    )

    val intentDispatcher: RemoteIntentDispatcher = RemoteIntentDispatcher(
        configProvider = { mutableState.value.config },
        recoverySuspendedProvider = { recoverySuspended },
        backend = backend,
    )

    fun startIfEnabled() {
        synchronized(lock) {
            applyServerStateLocked(mutableState.value.config)
        }
    }

    fun updateConfig(transform: (RemoteControlConfig) -> RemoteControlConfig): RemoteControlUiState {
        synchronized(lock) {
            val next = transform(mutableState.value.config).let {
                it.copy(port = it.port.coerceIn(1024, 65535))
            }
            store.write(next)
            applyServerStateLocked(next)
            return mutableState.value
        }
    }

    fun refreshLanIp(): RemoteControlUiState {
        synchronized(lock) {
            val updated = mutableState.value.copy(lanIp = lanIpDetector())
            mutableState.value = updated
            return updated
        }
    }

    /**
     * Crash-recovery safeguard (docs/DESIGN.md §7.1):
     * Automatically pauses HTTP/MCP listeners and Intent control while in recovery mode,
     * and restores the user's configured state once recovery mode is cleared.
     */
    fun setRecoverySuspended(suspended: Boolean) {
        synchronized(lock) {
            recoverySuspended = suspended
            applyServerStateLocked(mutableState.value.config)
        }
    }

    private fun applyServerStateLocked(config: RemoteControlConfig) {
        var error: String? = null
        if (recoverySuspended || !config.httpEnabled) {
            server.stop()
        } else {
            try {
                server.start(config.bindHost, config.port)
            } catch (e: Exception) {
                server.stop()
                error = e.message ?: e.javaClass.simpleName
            }
        }
        mutableState.value = RemoteControlUiState(
            config = config,
            running = server.isRunning,
            boundPort = server.boundPort,
            lanIp = lanIpDetector(),
            recoverySuspended = recoverySuspended,
            lastError = error,
        )
    }

    companion object {
        @Volatile private var instance: RemoteControlRuntime? = null

        fun get(context: Context): RemoteControlRuntime = instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext as ThetaApplication
                var holder: RemoteControlRuntime? = null
                val backend = HostRemoteControlBackend(app) { holder?.recoverySuspended == true }
                RemoteControlRuntime(
                    store = FileRemoteControlConfigStore(File(app.noBackupFilesDir, "remote-control.json")),
                    backend = backend,
                ).also {
                    holder = it
                    instance = it
                }
            }
        }
    }
}
