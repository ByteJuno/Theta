package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.content.Context
import android.content.pm.PackageManager
import io.github.bytejuno.thetacore.plugin.SHIZUKU_PACKAGE_NAME
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

internal data class ShizukuStatus(val installed: Boolean = false, val running: Boolean = false,
    val ready: Boolean = false, val requesting: Boolean = false, val failed: Boolean = false)

internal interface ShizukuPermissionBridge {
    fun installed(): Boolean
    fun running(): Boolean
    fun granted(): Boolean
    fun request()
}

internal class ShizukuPermission(private val bridge: ShizukuPermissionBridge) {
    private val mutable = MutableStateFlow(ShizukuStatus())
    val state = mutable.asStateFlow()
    fun refresh() {
        val installed = runCatching { bridge.installed() }.getOrDefault(false)
        val running = runCatching { bridge.running() }.getOrDefault(false)
        val ready = running && runCatching { bridge.granted() }.getOrDefault(false)
        mutable.value = ShizukuStatus(installed, running, ready,
            requesting = mutable.value.requesting && running && !ready, failed = mutable.value.failed)
    }
    /** Only the device-permissions button calls this method. */
    fun requestFromUser() {
        refresh()
        if (state.value.ready || state.value.requesting) return
        if (!state.value.running) { mutable.value = state.value.copy(failed = true); return }
        mutable.value = state.value.copy(requesting = true, failed = false)
        try { bridge.request() } catch (_: Exception) { result(false) }
    }
    fun result(granted: Boolean) {
        mutable.value = state.value.copy(requesting = false, failed = !granted)
        refresh()
    }
}

internal object ShizukuAccess {
    private const val REQUEST = 259
    @Volatile private var instance: ShizukuPermission? = null
    fun confirmed() = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() &&
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
    fun get(context: Context): ShizukuPermission = instance ?: synchronized(this) {
        instance ?: ShizukuPermission(object : ShizukuPermissionBridge {
            private val app = context.applicationContext
            override fun installed() = runCatching {
                app.packageManager.getApplicationInfo(SHIZUKU_PACKAGE_NAME, 0).enabled
            }.getOrDefault(false)
            override fun running() = Shizuku.pingBinder() && !Shizuku.isPreV11()
            override fun granted() = confirmed()
            override fun request() = Shizuku.requestPermission(REQUEST)
        }).also { permission ->
            instance = permission
            Shizuku.addBinderReceivedListenerSticky { permission.refresh() }
            Shizuku.addBinderDeadListener { permission.result(false) }
            Shizuku.addRequestPermissionResultListener { code, grant ->
                if (code == REQUEST) permission.result(grant == PackageManager.PERMISSION_GRANTED)
            }
            permission.refresh()
        }
    }
}
