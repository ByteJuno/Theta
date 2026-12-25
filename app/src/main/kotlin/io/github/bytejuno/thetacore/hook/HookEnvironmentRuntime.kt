package io.github.bytejuno.thetacore.hook

import android.content.Context
import android.content.Intent
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import io.github.bytejuno.thetacore.sdk.HookCall
import io.github.bytejuno.thetacore.sdk.HookMethodCallback
import io.github.bytejuno.thetacore.sdk.HookStringCallback
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

internal const val THETA_PACKAGE_NAME = "io.github.bytejuno.thetacore"
internal const val HOOK_CIRCUIT_BREAKER_THRESHOLD = 3

/** Mutable frame implementation passed into SDK [HookMethodCallback]s. */
internal class HookCallFrame(
    override val thisObject: Any?,
    override val args: Array<Any?>,
    override var result: Any? = null,
) : HookCall {
    var returnedEarly: Boolean = false
        private set

    override fun returnEarly(value: Any?) {
        returnedEarly = true
        result = value
    }
}

/**
 * Tracks consecutive callback exceptions and trips the circuit breaker once [threshold] is reached.
 * Any clean callback completion resets the consecutive fault count.
 */
internal class HookCircuitBreaker(
    private val threshold: Int = HOOK_CIRCUIT_BREAKER_THRESHOLD,
    private val onTrip: () -> Unit,
) {
    private val consecutiveFaults = AtomicInteger(0)

    fun recordSuccess() {
        consecutiveFaults.set(0)
    }

    fun recordFault() {
        if (consecutiveFaults.incrementAndGet() >= threshold) {
            onTrip()
        }
    }
}

/** Resolves a Java/Kotlin parameter type descriptor (primitives, arrays, class names) using [loader]. */
internal fun resolveHookParameterType(typeName: String, loader: ClassLoader): Class<*> {
    val trimmed = typeName.trim()
    require(trimmed.isNotEmpty()) { "Empty parameter type name" }
    return when (trimmed) {
        "boolean" -> Boolean::class.javaPrimitiveType!!
        "byte" -> Byte::class.javaPrimitiveType!!
        "short" -> Short::class.javaPrimitiveType!!
        "int" -> Int::class.javaPrimitiveType!!
        "long" -> Long::class.javaPrimitiveType!!
        "float" -> Float::class.javaPrimitiveType!!
        "double" -> Double::class.javaPrimitiveType!!
        "char" -> Char::class.javaPrimitiveType!!
        else -> if (trimmed.endsWith("[]")) {
            val component = resolveHookParameterType(trimmed.removeSuffix("[]"), loader)
            java.lang.reflect.Array.newInstance(component, 0).javaClass
        } else {
            Class.forName(trimmed, false, loader)
        }
    }
}

/** Resolves [methodName] on [className] (walking superclasses if not directly declared). */
internal fun resolveHookMethod(
    loader: ClassLoader,
    className: String,
    methodName: String,
    parameterTypes: List<String>,
): Method {
    require(className.isNotBlank() && methodName.isNotBlank()) { "Class and method names must be non-blank" }
    val params = parameterTypes.map { resolveHookParameterType(it, loader) }.toTypedArray()
    var current: Class<*>? = Class.forName(className, false, loader)
    var lastError: NoSuchMethodException? = null
    while (current != null) {
        try {
            return current.getDeclaredMethod(methodName, *params)
        } catch (error: NoSuchMethodException) {
            if (lastError == null) lastError = error
            current = current.superclass
        }
    }
    throw lastError ?: NoSuchMethodException("$className.$methodName")
}

/** Resolves all overloads of [methodName] on [className] (falling back to superclasses if none directly declared). */
internal fun resolveAllHookMethods(
    loader: ClassLoader,
    className: String,
    methodName: String,
): List<Method> {
    require(className.isNotBlank() && methodName.isNotBlank()) { "Class and method names must be non-blank" }
    var current: Class<*>? = Class.forName(className, false, loader)
    while (current != null) {
        val matches = current.declaredMethods.filter { it.name == methodName }
        if (matches.isNotEmpty()) return matches
        current = current.superclass
    }
    throw NoSuchMethodException("$className.$methodName")
}

/** Resolves a constructor with [parameterTypes] declared on [className]. */
internal fun resolveHookConstructor(
    loader: ClassLoader,
    className: String,
    parameterTypes: List<String>,
): Constructor<*> {
    require(className.isNotBlank()) { "Class name must be non-blank" }
    val params = parameterTypes.map { resolveHookParameterType(it, loader) }.toTypedArray()
    return Class.forName(className, false, loader).getDeclaredConstructor(*params)
}

/** Builds an explicit Intent targeting Theta with optional string extras. */
internal fun buildThetaActionIntent(action: String, extras: Map<String, String> = emptyMap()): Intent {
    require(action.isNotBlank()) { "Intent action must be non-blank" }
    return Intent(action).apply {
        setPackage(THETA_PACKAGE_NAME)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        extras.forEach { (key, value) ->
            if (key.isNotBlank()) putExtra(key, value)
        }
    }
}

internal fun startThetaIntentFromContext(
    context: Any,
    action: String,
    extras: Map<String, String> = emptyMap(),
): Boolean {
    val androidContext = context as? Context ?: return false
    return try {
        androidContext.startActivity(buildThetaActionIntent(action, extras))
        true
    } catch (_: Throwable) {
        false
    }
}

/** Builds the explicit ACTION_ASSIST wakeup intent targeting Theta. */
internal fun buildThetaWakeupIntent(initialText: String? = null, autoSend: Boolean = false): Intent {
    return Intent(Intent.ACTION_ASSIST).apply {
        setPackage(THETA_PACKAGE_NAME)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!initialText.isNullOrEmpty()) {
            putExtra(QuickEntryContract.EXTRA_INITIAL_TEXT, initialText)
        }
        if (autoSend) {
            putExtra(QuickEntryContract.EXTRA_AUTO_SEND, true)
        }
    }
}

internal fun launchThetaWakeupFromContext(
    context: Any,
    initialText: String? = null,
    autoSend: Boolean = false,
): Boolean {
    val androidContext = context as? Context ?: return false
    return try {
        androidContext.startActivity(buildThetaWakeupIntent(initialText, autoSend))
        true
    } catch (_: Throwable) {
        false
    }
}

/**
 * Pure-JVM execution wrappers shared by [ThetaHookModule] and unit tests.
 * Always check [isEnabled] dynamically, swallow callback exceptions into [breaker],
 * and never swallow exceptions thrown by the original target method itself.
 */
internal object HookMethodInterceptors {
    fun invokeAfterString(
        isEnabled: () -> Boolean,
        breaker: HookCircuitBreaker,
        callback: HookStringCallback,
        proceed: () -> Any?,
    ): Any? {
        val original = proceed()
        if (!isEnabled() || original !is String) return original
        return try {
            val transformed = callback.transform(original)
            breaker.recordSuccess()
            transformed
        } catch (_: Throwable) {
            breaker.recordFault()
            original
        }
    }

    fun invokeBeforeMethod(
        isEnabled: () -> Boolean,
        breaker: HookCircuitBreaker,
        callback: HookMethodCallback,
        thisObject: Any?,
        originalArgs: Array<Any?>,
        proceed: (Array<Any?>) -> Any?,
    ): Any? {
        if (!isEnabled()) return proceed(originalArgs)
        val argsCopy = originalArgs.copyOf()
        val frame = HookCallFrame(thisObject = thisObject, args = argsCopy)
        val callbackOk = try {
            callback.handle(frame)
            breaker.recordSuccess()
            true
        } catch (_: Throwable) {
            breaker.recordFault()
            false
        }
        if (callbackOk && frame.returnedEarly) {
            return frame.result
        }
        return proceed(if (callbackOk) frame.args else originalArgs)
    }

    fun invokeAfterMethod(
        isEnabled: () -> Boolean,
        breaker: HookCircuitBreaker,
        callback: HookMethodCallback,
        thisObject: Any?,
        originalArgs: Array<Any?>,
        proceed: () -> Any?,
    ): Any? {
        val originalResult = proceed()
        if (!isEnabled()) return originalResult
        val frame = HookCallFrame(thisObject = thisObject, args = originalArgs.copyOf(), result = originalResult)
        return try {
            callback.handle(frame)
            breaker.recordSuccess()
            frame.result
        } catch (_: Throwable) {
            breaker.recordFault()
            originalResult
        }
    }
}
