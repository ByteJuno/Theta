package io.github.bytejuno.thetacore.sdk

/** Full-trust target-process Hook contract. Xposed types never cross this bridge. */
interface HookPlugin {
    fun install(environment: HookEnvironment)
}

/** Mutable call frame exposed to [HookMethodCallback]. No libxposed types leak here. */
interface HookCall {
    val thisObject: Any?
    val args: Array<Any?>
    var result: Any?

    /** Short-circuit the target method (effective during `beforeMethod`) and return [value]. */
    fun returnEarly(value: Any? = null)
}

fun interface HookMethodCallback {
    fun handle(call: HookCall)
}

interface HookEnvironment {
    /** Intercept a zero-argument String method after its original returns successfully. */
    fun afterString(className: String, methodName: String, callback: HookStringCallback)

    /**
     * Intercept a method before its original implementation runs.
     * Mutate [HookCall.args] to change arguments, or call [HookCall.returnEarly] to skip the original method.
     */
    fun beforeMethod(
        className: String,
        methodName: String,
        parameterTypes: List<String> = emptyList(),
        callback: HookMethodCallback,
    ) {
        throw UnsupportedOperationException("beforeMethod is not supported by this host")
    }

    /**
     * Intercept a method after its original implementation returns successfully.
     * Read or replace [HookCall.result].
     */
    fun afterMethod(
        className: String,
        methodName: String,
        parameterTypes: List<String> = emptyList(),
        callback: HookMethodCallback,
    ) {
        throw UnsupportedOperationException("afterMethod is not supported by this host")
    }

    /**
     * Wake Theta from a hooked target process via an explicit `ACTION_ASSIST` intent.
     * Accepts a platform `android.content.Context` as [context] without binding SDK signatures to Android types.
     */
    fun launchThetaWakeup(
        context: Any,
        initialText: String? = null,
        autoSend: Boolean = false,
    ): Boolean = false

    /** Target slot identifier (e.g. "system" or a package name) for which this hook is being installed. */
    val target: String
        get() = ""

    /**
     * Record a lightweight diagnostic line inside the target process ring buffer for UI / AI inspection.
     * Hosts must never block or throw from this method.
     */
    fun logDiagnostic(message: String) {}
}

fun interface HookStringCallback {
    fun transform(original: String): String
}
