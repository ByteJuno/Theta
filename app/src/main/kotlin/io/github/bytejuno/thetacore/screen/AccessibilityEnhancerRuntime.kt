package io.github.bytejuno.thetacore.screen

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun hasWriteSecureSettings(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

internal class AccessibilityEnhancerRuntime private constructor(private val context: Context) {
    val store = AccessibilityEnhancerStore(context.noBackupFilesDir)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val enhancer = AccessibilityEnhancer(context.packageName, ThetaAccessibilityService::class.java.name,
        object : AccessibilitySettings {
            override val hasPermission get() = hasWriteSecureSettings(context)
            override val connected get() = ThetaAccessibilityService.connected != null
            override val connectionGeneration get() = ThetaAccessibilityService.connectionGeneration.value
            override fun services() = Settings.Secure.getString(context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            override fun writeServices(value: String) = Settings.Secure.putString(context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, value)
            override fun enableAccessibility() = Settings.Secure.putInt(context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            override suspend fun awaitReady(afterGeneration: Long) = withTimeoutOrNull(1_500) {
                ThetaAccessibilityService.connectionGeneration.first {
                    it > afterGeneration && ThetaAccessibilityService.connected != null
                }
            } != null
        }, { store.enabled.value }, SystemClock::elapsedRealtime)

    fun install() {
        if (Application.getProcessName() != context.packageName) return
        scope.launch { store.load(); ensureAutomatically() }
    }

    suspend fun ensureAutomatically(): Boolean {
        if (!store.enabled.value || !hasWriteSecureSettings(context)) return false
        if (ThetaAccessibilityService.connected != null) return true
        return withContext(Dispatchers.IO) {
            withTimeoutOrNull(2_000) {
                enhancer.ensureReady(automatic = true) in setOf(
                    AccessibilityEnhancementResult.ENABLED, AccessibilityEnhancementResult.ALREADY_CONNECTED)
            } ?: false
        }
    }

    suspend fun restart(): AccessibilityEnhancementResult = withContext(Dispatchers.IO) {
        enhancer.ensureReady(forceRestart = ThetaAccessibilityService.connected != null)
    }

    companion object {
        @Volatile private var instance: AccessibilityEnhancerRuntime? = null
        fun get(context: Context): AccessibilityEnhancerRuntime = instance ?: synchronized(this) {
            instance ?: AccessibilityEnhancerRuntime(context.applicationContext).also { instance = it }
        }
    }
}
