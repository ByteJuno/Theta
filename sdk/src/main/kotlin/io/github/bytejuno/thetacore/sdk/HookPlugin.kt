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

    /** Target process [ClassLoader] during [HookPlugin.install], or null if unavailable. */
    val classLoader: ClassLoader?
        get() = null

    /** Target process name (e.g. "system_server" or a package/process name). */
    val processName: String
        get() = ""

    /** Target process Android Context when available (non-null for app targets during Application.attach). */
    val appContext: Any?
        get() = null

    /** Intercept every declared overload of [methodName] on [className] before invocation. Returns hook count. */
    fun beforeAllMethods(
        className: String,
        methodName: String,
        callback: HookMethodCallback,
    ): Int {
        throw UnsupportedOperationException("beforeAllMethods is not supported by this host")
    }

    /** Intercept every declared overload of [methodName] on [className] after invocation. Returns hook count. */
    fun afterAllMethods(
        className: String,
        methodName: String,
        callback: HookMethodCallback,
    ): Int {
        throw UnsupportedOperationException("afterAllMethods is not supported by this host")
    }

    /** Intercept a specific reflectively discovered [java.lang.reflect.Method] before invocation. */
    fun beforeDeclaredMethod(
        method: java.lang.reflect.Method,
        callback: HookMethodCallback,
    ) {
        throw UnsupportedOperationException("beforeDeclaredMethod is not supported by this host")
    }

    /** Intercept a specific reflectively discovered [java.lang.reflect.Method] after invocation. */
    fun afterDeclaredMethod(
        method: java.lang.reflect.Method,
        callback: HookMethodCallback,
    ) {
        throw UnsupportedOperationException("afterDeclaredMethod is not supported by this host")
    }

    /** Intercept a constructor on [className] before execution. */
    fun beforeConstructor(
        className: String,
        parameterTypes: List<String> = emptyList(),
        callback: HookMethodCallback,
    ) {
        throw UnsupportedOperationException("beforeConstructor is not supported by this host")
    }

    /** Intercept a constructor on [className] after execution. */
    fun afterConstructor(
        className: String,
        parameterTypes: List<String> = emptyList(),
        callback: HookMethodCallback,
    ) {
        throw UnsupportedOperationException("afterConstructor is not supported by this host")
    }

    /** Launch a Theta activity intent with optional string extras from a hooked process. */
    fun startThetaIntent(
        context: Any,
        action: String,
        extras: Map<String, String> = emptyMap(),
    ): Boolean = false

    /**
     * Record a lightweight diagnostic line inside the target process ring buffer for UI / AI inspection.
     * Hosts must never block or throw from this method.
     */
    fun logDiagnostic(message: String) {}
}

fun interface HookStringCallback {
    fun transform(original: String): String
}
