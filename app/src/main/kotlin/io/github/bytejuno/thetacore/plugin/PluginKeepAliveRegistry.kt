package io.github.bytejuno.thetacore.plugin

import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.bytejuno.thetacore.sdk.KeepAliveBridge
import io.github.bytejuno.thetacore.sdk.KeepAliveLease
import io.github.bytejuno.thetacore.sdk.UnsupportedKeepAliveBridge
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ActiveKeepAliveLease(
    val pluginId: String,
    val leaseId: String,
    val title: String,
    val detail: String,
)

/** Owned by the host application. One lock orders lease changes, the boot marker and service requests. */
internal class PluginKeepAliveRegistry(private val app: Context) {
    private val marker = app.noBackupFilesDir.toPath().resolve("has_active_leases")
    private val lock = Any()
    private val bridges = mutableMapOf<String, PluginBridge>()
    private val leases = linkedMapOf<Pair<String, String>, Lease>()
    private val active = MutableStateFlow(emptyList<ActiveKeepAliveLease>())
    private val suspended = MutableStateFlow(false)
    val activeLeases = active.asStateFlow()
    val recoverySuspended = suspended.asStateFlow()

    fun bridgeFor(pluginId: String): KeepAliveBridge = synchronized(lock) {
        if (suspended.value) UnsupportedKeepAliveBridge
        else bridges.getOrPut(pluginId) { PluginBridge(pluginId) }
    }

    fun revokeAllForPlugin(pluginId: String) = synchronized(lock) {
        bridges.remove(pluginId)
        if (leases.keys.removeAll { it.first == pluginId }) publishLeaseChange()
    }

    fun suspendForCrashRecovery() = synchronized(lock) {
        if (suspended.value) return@synchronized
        suspended.value = true
        bridges.clear()
        leases.clear()
        setBootRestoreEnabled(false)
        active.value = emptyList()
        stopService()
    }

    fun setBootRestoreEnabled(enabled: Boolean) = synchronized(lock) {
        try {
            Files.createDirectories(marker.parent)
            val pending = Files.createTempFile(marker.parent, "plugin-keepalive-", ".tmp")
            try {
                val value = if (enabled && !suspended.value) 1.toByte() else 0.toByte()
                FileChannel.open(pending, WRITE, NOFOLLOW_LINKS).use { channel ->
                    val bytes = ByteBuffer.wrap(byteArrayOf(value))
                    while (bytes.hasRemaining()) channel.write(bytes)
                    channel.force(true)
                }
                // ATOMIC_MOVE replaces the directory entry itself, including a stale symlink.
                Files.move(pending, marker, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(pending)
            }
        } catch (error: IOException) {
            Log.w(TAG, "Could not persist plugin boot restore state", error)
        } catch (error: SecurityException) {
            Log.w(TAG, "Could not access plugin boot restore state", error)
        }
    }

    fun isBootRestoreEnabled(): Boolean = synchronized(lock) {
        if (suspended.value) return@synchronized false
        try {
            if (!Files.isRegularFile(marker, NOFOLLOW_LINKS)) return@synchronized false
            Files.newInputStream(marker, READ, NOFOLLOW_LINKS).use { it.read() == 1 && it.read() == -1 }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun startBootRestore() = synchronized(lock) {
        if (isBootRestoreEnabled()) startService(bootWake = true)
    }

    /** Orders an idle stop against acquisitions from plugin worker threads. */
    fun stopIfIdle(clearBootRestore: Boolean, stop: () -> Unit) = synchronized(lock) {
        if (leases.isNotEmpty()) return@synchronized
        if (clearBootRestore && !suspended.value) setBootRestoreEnabled(false)
        stop()
    }

    private fun publishLeaseChange() {
        val wasEmpty = active.value.isEmpty()
        val isEmpty = leases.isEmpty()
        if (wasEmpty != isEmpty) setBootRestoreEnabled(!isEmpty)
        active.value = leases.values.map { it.status }
        if (wasEmpty && !isEmpty) startService(bootWake = false)
        if (!wasEmpty && isEmpty) stopService()
    }

    private fun stopService() {
        try {
            app.stopService(Intent(app, PluginKeepAliveService::class.java))
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Android disallowed plugin keep-alive service stop", error)
        } catch (error: SecurityException) {
            Log.w(TAG, "Plugin keep-alive service stop unavailable", error)
        }
    }

    private fun startService(bootWake: Boolean) {
        try {
            app.startForegroundService(Intent(app, PluginKeepAliveService::class.java)
                .putExtra(PluginKeepAliveService.EXTRA_BOOT_WAKE, bootWake))
        } catch (error: IllegalStateException) {
            // Includes ForegroundServiceStartNotAllowedException on restricted Android starts.
            Log.w(TAG, "Android disallowed plugin keep-alive service start", error)
        } catch (error: SecurityException) {
            Log.w(TAG, "Plugin keep-alive service permission unavailable", error)
        }
    }

    private inner class PluginBridge(private val pluginId: String) : KeepAliveBridge {
        private fun isCurrent() = bridges[pluginId] === this && !suspended.value

        override val supported get() = synchronized(lock) { isCurrent() }

        override fun acquire(id: String, title: String, detail: String): KeepAliveLease = synchronized(lock) {
            if (!isCurrent()) return@synchronized UnsupportedKeepAliveBridge.acquire(id, title, detail)
            val lease = Lease(ActiveKeepAliveLease(pluginId, id, title, detail))
            leases[pluginId to id] = lease
            publishLeaseChange()
            lease
        }

        override fun activeLeaseIds(): Set<String> = synchronized(lock) {
            if (!isCurrent()) emptySet()
            else leases.keys.filter { it.first == pluginId }.mapTo(linkedSetOf()) { it.second }
        }
    }

    private inner class Lease(var status: ActiveKeepAliveLease) : KeepAliveLease {
        override val id = status.leaseId
        private val key = status.pluginId to id

        override fun updateStatus(title: String, detail: String) = synchronized(lock) {
            if (leases[key] !== this) return@synchronized
            status = status.copy(title = title, detail = detail)
            active.value = leases.values.map { it.status }
        }

        override fun release() = synchronized(lock) {
            if (leases[key] !== this) return@synchronized
            leases.remove(key)
            publishLeaseChange()
        }
    }

    private companion object {
        const val TAG = "ThetaPluginKeepAlive"
    }
}
