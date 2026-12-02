package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Backends return only after all their work has exited, including cancellation cleanup. */
internal interface ScreenControlBackend {
    val ready: Boolean
    suspend fun execute(action: ScreenAction): ScreenReply
}

internal data class ScreenAction(val name: String, val args: JsonObject) {
    val writes get() = name !in setOf("screen_capture", "screen_ui_tree", "app_list")
    fun number(key: String, default: Int = 0) = args[key]?.jsonPrimitive?.int ?: default
    fun text(key: String) = args.getValue(key).jsonPrimitive.content
}

internal data class ScreenReply(
    val result: ToolResult,
    /** True only with positive evidence that no action started; never retry UNKNOWN. */
    val unavailableBeforeStart: Boolean = false,
)

internal interface ScreenCaptureVisibilityHook {
    suspend fun beforeCapture()
    suspend fun afterCapture()
}

internal class ScreenController(
    private val root: ScreenControlBackend,
    private val accessibility: ScreenControlBackend,
    private val unavailableMessage: () -> String,
    private val visibility: ScreenCaptureVisibilityHook? = null,
    private val ensureAccessibilityReady: suspend () -> Boolean = { false },
    private val confirmRoot: suspend (ToolEnv) -> Boolean = { false },
) {
    private suspend fun rootAvailable(env: ToolEnv?) = root.ready || (env != null && confirmRoot(env))

    suspend fun execute(action: ScreenAction, env: ToolEnv? = null): ToolResult {
        currentCoroutineContext().ensureActive()
        if (action.name == "screen_ui_tree") return readTree(action, env)
        // Keep the floating task entry available while a cold check waits for approval.
        val attemptRecovery = !root.ready && !accessibility.ready
        val recovered = attemptRecovery && ensureAccessibilityReady()
        val useRoot = if (recovered && accessibility.ready) false else rootAvailable(env)
        // A capsule omitted from a screenshot must not intercept the subsequent tool gesture.
        val hideOverlay = action.name in setOf("screen_capture", "screen_tap", "screen_long_press", "screen_swipe")
        try {
            if (hideOverlay) visibility?.beforeCapture()
            if (useRoot) {
                val reply = root.execute(action)
                if (!reply.unavailableBeforeStart) return reply.result
            }
            currentCoroutineContext().ensureActive()
            if (!accessibility.ready && !attemptRecovery) ensureAccessibilityReady()
            if (accessibility.ready) return accessibility.execute(action).result
            return ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
        } finally {
            if (hideOverlay) withContext(NonCancellable) { visibility?.afterCapture() }
        }
    }

    private suspend fun readTree(action: ScreenAction, env: ToolEnv?): ToolResult {
        if (!accessibility.ready) ensureAccessibilityReady()
        // Reading the in-memory tree is cheap and has no action to replay on fallback.
        val reply = if (accessibility.ready) try {
            accessibility.execute(action)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } else null
        val nodes = (reply?.result?.structured as? JsonObject)?.get("nodes") as? JsonArray
        if (reply != null && !reply.unavailableBeforeStart && !reply.result.isError && !nodes.isNullOrEmpty()) {
            return reply.result
        }
        // execute() returns only once the previous worker and its cleanup have exited.
        currentCoroutineContext().ensureActive()
        if (rootAvailable(env)) return root.execute(action).result
        return reply?.result ?: ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
    }
}

internal fun unavailableScreenReply(message: String) = ScreenReply(
    ToolResult(message, isError = true, effect = ToolEffect.NONE), unavailableBeforeStart = true,
)
