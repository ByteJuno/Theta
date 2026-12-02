package io.github.bytejuno.thetacore.screen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun isOwnAccessibilityComponent(entry: String, packageName: String, className: String): Boolean {
    val parts = entry.split('/')
    if (parts.size != 2 || parts[0] != packageName) return false
    val fullClass = if (parts[1].startsWith('.')) packageName + parts[1] else parts[1]
    return fullClass == className
}

internal fun withoutOwnAccessibilityService(raw: String, packageName: String, className: String): String =
    raw.split(':').filterNot { isOwnAccessibilityComponent(it, packageName, className) }.joinToString(":")

internal fun withOwnAccessibilityService(raw: String, packageName: String, className: String): String {
    val other = withoutOwnAccessibilityService(raw, packageName, className)
    val shortClass = if (className.startsWith("$packageName.")) className.removePrefix(packageName) else className
    return (if (other.isEmpty()) "" else "$other:") + "$packageName/$shortClass"
}

internal fun accessibilityGrantCommand(packageName: String): String {
    require(packageName.length <= 255 && Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+").matches(packageName))
    return "pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
}

internal fun accessibilityAdbCommand(packageName: String) = "adb shell " + accessibilityGrantCommand(packageName)

internal enum class AccessibilityEnhancementResult {
    ENABLED, ALREADY_CONNECTED, MISSING_PERMISSION, WRITE_FAILED, REBIND_TIMED_OUT, DISABLED, COOLING_DOWN,
}

internal interface AccessibilitySettings {
    val hasPermission: Boolean
    val connected: Boolean
    val connectionGeneration: Long
    fun services(): String
    fun writeServices(value: String): Boolean
    fun enableAccessibility(): Boolean
    suspend fun awaitReady(afterGeneration: Long): Boolean
}

internal class AccessibilityEnhancer(
    private val packageName: String,
    private val className: String,
    private val settings: AccessibilitySettings,
    private val automaticAllowed: () -> Boolean,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val mutex = Mutex()
    private var lastAutomaticAttempt: Long? = null

    suspend fun ensureReady(automatic: Boolean = false, forceRestart: Boolean = false): AccessibilityEnhancementResult {
        if (automatic && !automaticAllowed()) return AccessibilityEnhancementResult.DISABLED
        return mutex.withLock {
            try {
                if (automatic && !automaticAllowed()) return@withLock AccessibilityEnhancementResult.DISABLED
                if (!settings.hasPermission) return@withLock AccessibilityEnhancementResult.MISSING_PERMISSION
                if (settings.connected && !forceRestart) return@withLock AccessibilityEnhancementResult.ALREADY_CONNECTED
                if (automatic) {
                    val now = nowMillis()
                    if (lastAutomaticAttempt?.let { now - it in 0 until 15_000 } == true)
                        return@withLock AccessibilityEnhancementResult.COOLING_DOWN
                    lastAutomaticAttempt = now
                }
                currentCoroutineContext().ensureActive()
                if (automatic) recover(automatic, forceRestart) else withContext(NonCancellable) {
                    withTimeoutOrNull(2_000) { recover(automatic, forceRestart) }
                        ?: AccessibilityEnhancementResult.REBIND_TIMED_OUT
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                AccessibilityEnhancementResult.MISSING_PERMISSION
            } catch (_: Exception) {
                AccessibilityEnhancementResult.WRITE_FAILED
            }
        }
    }

    private suspend fun recover(automatic: Boolean, forceRestart: Boolean): AccessibilityEnhancementResult {
        val generation = settings.connectionGeneration
        val raw = settings.services()
        if (forceRestart || raw.split(':').any { isOwnAccessibilityComponent(it, packageName, className) }) {
            if (automatic && !automaticAllowed()) return AccessibilityEnhancementResult.DISABLED
            if (!settings.writeServices(withoutOwnAccessibilityService(raw, packageName, className)))
                return AccessibilityEnhancementResult.WRITE_FAILED
            pause(150)
        }
        if (automatic && !automaticAllowed()) return AccessibilityEnhancementResult.DISABLED
        if (!settings.hasPermission) return AccessibilityEnhancementResult.MISSING_PERMISSION
        if (!settings.writeServices(withOwnAccessibilityService(settings.services(), packageName, className)))
            return AccessibilityEnhancementResult.WRITE_FAILED
        if (automatic && !automaticAllowed()) return AccessibilityEnhancementResult.DISABLED
        if (!settings.enableAccessibility()) return AccessibilityEnhancementResult.WRITE_FAILED
        return if (settings.awaitReady(generation)) AccessibilityEnhancementResult.ENABLED
        else AccessibilityEnhancementResult.REBIND_TIMED_OUT
    }
}
