package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Backends return only after all their work has exited, including cancellation cleanup. */
internal interface ScreenControlBackend {
    val ready: Boolean
    suspend fun execute(action: ScreenAction): ScreenReply
}

internal data class ScreenAction(
    val name: String,
    val args: JsonObject,
    val annotateNodes: List<IndexedScreenNode> = emptyList(),
    val targetBounds: ScreenBounds? = null,
    val displayWidth: Int = 1080,
    val displayHeight: Int = 2400,
) {
    val writes get() = name !in READ_SCREEN_TOOLS
    fun number(key: String, default: Int = 0) = args[key]?.jsonPrimitive?.int ?: default
    fun optionalNumber(key: String): Int? = args[key]?.jsonPrimitive?.intOrNull
    fun text(key: String) = args.getValue(key).jsonPrimitive.content
    fun optionalText(key: String): String? = args[key]?.jsonPrimitive?.contentOrNull
    fun boolean(key: String, default: Boolean = false) = args[key]?.jsonPrimitive?.booleanOrNull ?: default

    companion object {
        val READ_SCREEN_TOOLS = setOf(
            "screen_capture",
            "screen_ui_tree",
            "screen_observe",
            "screen_zoom",
            "screen_wait",
            "app_list",
            "app_search",
        )
    }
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

internal interface ScreenAfterActionPolicy {
    fun settleDelayMs(actionName: String): Long
    fun initialDelayMs(actionName: String): Long = minOf(settleDelayMs(actionName), 90L)
    fun pollIntervalMs(actionName: String): Long = 60L
    val enabled: Boolean get() = true
}

internal object DefaultScreenAfterActionPolicy : ScreenAfterActionPolicy {
    override fun settleDelayMs(actionName: String): Long = when (actionName) {
        "screen_swipe", "screen_scroll" -> 320L
        "app_launch" -> 450L
        "screen_input_text" -> 240L
        else -> 260L
    }

    override fun initialDelayMs(actionName: String): Long = when (actionName) {
        "screen_swipe", "screen_scroll" -> 90L
        "app_launch" -> 100L
        "screen_input_text" -> 60L
        else -> 70L
    }

    override fun pollIntervalMs(actionName: String): Long = when (actionName) {
        "app_launch" -> 75L
        "screen_swipe", "screen_scroll" -> 65L
        else -> 55L
    }
}

internal fun interface ScreenRoute { suspend fun execute(action: ScreenAction, env: ToolEnv?): ToolResult? }

internal class ScreenController(
    private val root: ScreenControlBackend,
    private val accessibility: ScreenControlBackend,
    private val unavailableMessage: () -> String,
    private val visibility: ScreenCaptureVisibilityHook? = null,
    private val ensureAccessibilityReady: suspend () -> Boolean = { false },
    private val displaySizeProvider: () -> Pair<Int, Int> = { 1080 to 2400 },
    private val afterActionPolicy: ScreenAfterActionPolicy? = null,
    private val treeCollector: (suspend (Int) -> CompactTreeResult?)? = null,
    private val preferredRoute: ScreenRoute? = null,
    private val mainScreenGuardProvider: () -> MainScreenControlGuard? = { null },
    private val confirmRoot: suspend (ToolEnv) -> Boolean = { false },
) {
    private val latestSnapshot = AtomicReference<ScreenObservationSnapshot?>(null)
    private val consecutiveStagnant = AtomicInteger(0)

    internal fun currentSnapshot(): ScreenObservationSnapshot? = latestSnapshot.get()
    internal fun clearSnapshot() {
        latestSnapshot.set(null)
        consecutiveStagnant.set(0)
    }

    private suspend fun rootAvailable(env: ToolEnv?) = root.ready || (env != null && confirmRoot(env))

    private fun currentDisplayDimensions(): Pair<Int, Int> {
        val (w, h) = runCatching { displaySizeProvider() }.getOrDefault(1080 to 2400)
        return (if (w in 1..32767) w else 1080) to (if (h in 1..32767) h else 2400)
    }

    private fun publishTree(tree: CompactTreeResult, displayW: Int, displayH: Int): ScreenObservationSnapshot {
        val id = ScreenObservationIds.next()
        val snap = ScreenObservationSnapshot(
            observationId = id,
            packageName = tree.packageName,
            displayWidth = displayW,
            displayHeight = displayH,
            nodes = tree.kept,
            truncated = tree.truncated,
            signature = screenNodeSignature(tree.kept),
        )
        latestSnapshot.set(snap)
        return snap
    }

    private fun publishTreeJson(json: JsonObject, displayW: Int, displayH: Int): ScreenObservationSnapshot? {
        val rawNodes = (json["nodes"] as? JsonArray) ?: return null
        val pkg = json["package"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val truncated = json["truncated"]?.jsonPrimitive?.booleanOrNull ?: false
        val indexed = rawNodes.mapIndexedNotNull { fallbackIdx, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val b = obj["bounds"] as? JsonArray
            val left = b?.getOrNull(0)?.jsonPrimitive?.intOrNull ?: 0
            val top = b?.getOrNull(1)?.jsonPrimitive?.intOrNull ?: 0
            val right = b?.getOrNull(2)?.jsonPrimitive?.intOrNull ?: (left + 1)
            val bottom = b?.getOrNull(3)?.jsonPrimitive?.intOrNull ?: (top + 1)
            val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: fallbackIdx
            val rect = ScreenBounds(left, top, right, bottom)
            val clickable = obj["clickable"]?.jsonPrimitive?.booleanOrNull ?: false
            val longClickable = obj["longClickable"]?.jsonPrimitive?.booleanOrNull ?: false
            val scrollable = obj["scrollable"]?.jsonPrimitive?.booleanOrNull ?: false
            IndexedScreenNode(
                index = idx,
                node = ScreenNode(
                    packageName = pkg,
                    className = obj["class"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    left = left, top = top, right = right, bottom = bottom,
                    visible = true,
                    clickable = clickable,
                    editable = obj["editable"]?.jsonPrimitive?.booleanOrNull ?: false,
                    scrollable = scrollable,
                    password = obj["password"]?.jsonPrimitive?.booleanOrNull ?: false,
                    resourceId = obj["resourceId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    checkable = obj.containsKey("checked"),
                    checked = obj["checked"]?.jsonPrimitive?.booleanOrNull ?: false,
                    selected = obj["selected"]?.jsonPrimitive?.booleanOrNull ?: false,
                    longClickable = longClickable,
                    focused = obj["focused"]?.jsonPrimitive?.booleanOrNull ?: false,
                    enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                    hint = obj["hint"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    clickBounds = rect.takeIf { clickable },
                    longClickBounds = rect.takeIf { longClickable },
                    scrollBounds = rect.takeIf { scrollable },
                ),
            )
        }
        val id = ScreenObservationIds.next()
        val snap = ScreenObservationSnapshot(
            observationId = id,
            packageName = pkg,
            displayWidth = displayW,
            displayHeight = displayH,
            nodes = indexed,
            truncated = truncated,
            signature = screenNodeSignature(indexed),
        )
        latestSnapshot.set(snap)
        return snap
    }

    private suspend inline fun <T> withMainScreenWriteGuard(
        env: ToolEnv?,
        actionWrites: Boolean,
        block: () -> T,
    ): T {
        val guard = if (actionWrites) mainScreenGuardProvider() else null
        if (guard == null) return block()
        guard.armForRun(env?.runId, env?.sessionId)
        guard.beginControlWindow(env?.runId, env?.sessionId)
        return try {
            block()
        } finally {
            guard.endControlWindow()
        }
    }

    private suspend inline fun <T> withSelfInjection(guard: MainScreenControlGuard?, block: () -> T): T {
        if (guard == null) return block()
        guard.beginSelfInjection()
        return try {
            block()
        } finally {
            guard.endSelfInjection()
        }
    }

    suspend fun execute(action: ScreenAction, env: ToolEnv? = null): ToolResult {
        currentCoroutineContext().ensureActive()
        preferredRoute?.execute(action, env)?.let { return it }
        return when (action.name) {
            "screen_ui_tree" -> readTree(action, env)
            "screen_observe" -> observeScreen(action, env)
            "screen_capture" -> captureScreen(action, env)
            "screen_zoom" -> executeZoom(action, env)
            "screen_wait" -> executeWait(action, env)
            "screen_actions" -> withMainScreenWriteGuard(env, true) { executeBatch(action, env) }
            "screen_tap_element", "screen_long_press_element" -> withMainScreenWriteGuard(env, action.writes) { executeElementTouch(action, env) }
            "screen_scroll" -> withMainScreenWriteGuard(env, action.writes) { executeScroll(action, env) }
            "screen_input_text" -> withMainScreenWriteGuard(env, action.writes) { executeInputText(action, env) }
            "screen_tap", "screen_long_press", "screen_swipe" -> withMainScreenWriteGuard(env, action.writes) { executeCoordinateGesture(action, env) }
            else -> withMainScreenWriteGuard(env, action.writes) { executeStandard(action, env) }
        }
    }

    private suspend fun executeSingleInBatch(action: ScreenAction, env: ToolEnv?): ToolResult = when (action.name) {
        "screen_wait" -> executeWait(action, env)
        "screen_tap_element", "screen_long_press_element" -> executeElementTouch(action, env, skipAfterAction = true)
        "screen_scroll" -> executeScroll(action, env, skipAfterAction = true)
        "screen_input_text" -> executeInputText(action, env, skipAfterAction = true)
        "screen_tap", "screen_long_press", "screen_swipe" -> executeCoordinateGesture(action, env, skipAfterAction = true)
        else -> executeStandard(action, env, skipAfterAction = true)
    }

    private suspend fun executeBatch(action: ScreenAction, env: ToolEnv?): ToolResult {
        val steps = action.args["steps"] as? JsonArray
            ?: return ToolResult("Missing steps array for screen_actions.", isError = true, effect = ToolEffect.NONE)
        if (steps.isEmpty()) {
            return ToolResult("screen_actions requires at least 1 step.", isError = true, effect = ToolEffect.NONE)
        }
        val beforeBatch = latestSnapshot.get()
        var anyApplied = false
        var completed = 0
        var lastActionName = "screen_tap"
        var lastStepResult: ToolResult? = null
        val stepReports = mutableListOf<JsonObject>()
        val settleEnabled = afterActionPolicy?.enabled == true
        val zeroGap = afterActionPolicy != null && afterActionPolicy.settleDelayMs("screen_tap") <= 0L

        for ((idx, element) in steps.withIndex()) {
            currentCoroutineContext().ensureActive()
            val stepObj = element.jsonObject
            val subName = stepObj.getValue("action").jsonPrimitive.content
            val customDelayMs = stepObj["delayAfterMs"]?.jsonPrimitive?.intOrNull
            val subArgs = buildJsonObject {
                stepObj.forEach { (k, v) ->
                    if (k != "action" && k != "delayAfterMs") put(k, v)
                }
            }
            val subAction = ScreenAction(subName, subArgs)
            val stepRes = executeSingleInBatch(subAction, env)
            if (stepRes.effect == ToolEffect.APPLIED) anyApplied = true
            lastActionName = subName
            lastStepResult = stepRes

            if (stepRes.isError) {
                stepReports += buildJsonObject {
                    put("step", idx)
                    put("action", subName)
                    put("ok", false)
                    put("error", stepRes.text)
                }
                val finalEffect = when {
                    stepRes.effect == ToolEffect.UNKNOWN -> ToolEffect.UNKNOWN
                    anyApplied || stepRes.effect == ToolEffect.APPLIED -> ToolEffect.APPLIED
                    else -> ToolEffect.NONE
                }
                val (dw, dh) = currentDisplayDimensions()
                val afterFailure = if (settleEnabled) collectLightweightObservation(dw, dh) else null
                val structured = buildJsonObject {
                    put("completedSteps", completed)
                    put("totalSteps", steps.size)
                    put("failedStep", idx)
                    put("steps", JsonArray(stepReports))
                    if (afterFailure != null) {
                        val afterNodes = compactScreenTreeWithNodes(
                            afterFailure.nodes.map { it.node },
                            afterFailure.truncated,
                            SCREEN_AFTER_ACTION_NODES,
                            afterFailure.observationId,
                        ).json["nodes"] ?: JsonArray(emptyList())
                        putJsonObject("after") {
                            put("observationId", afterFailure.observationId)
                            put("package", afterFailure.packageName)
                            put("truncated", afterFailure.truncated)
                            put("nodes", afterNodes)
                        }
                    }
                }
                return ToolResult(
                    text = stepRes.text.ifBlank { "Batch stopped at step $idx ($subName)." },
                    structured = structured,
                    isError = true,
                    effect = finalEffect,
                )
            }

            completed++
            // Invalidate prior observation after a mutating step so subsequent steps cannot blindly use stale indices.
            if (subAction.writes) latestSnapshot.set(null)
            stepReports += buildJsonObject {
                put("step", idx)
                put("action", subName)
                put("ok", true)
            }
            if (idx < steps.lastIndex) {
                val gap = customDelayMs?.toLong()
                    ?: if (zeroGap) 0L else defaultBatchStepDelayMs(subName)
                if (gap > 0L) delay(gap)
            }
        }

        val summary = buildJsonObject {
            put("completedSteps", completed)
            put("totalSteps", steps.size)
            put("steps", JsonArray(stepReports))
            if (lastActionName == "screen_wait") {
                val waitObj = lastStepResult?.structured as? JsonObject
                waitObj?.get("matched")?.let { put("matched", it) }
                waitObj?.get("observationId")?.let { put("observationId", it) }
                waitObj?.get("package")?.let { put("package", it) }
                waitObj?.get("nodes")?.let { put("nodes", it) }
            }
        }
        val base = ToolResult(
            text = lastStepResult?.text.orEmpty(),
            structured = summary,
            isError = false,
            effect = if (anyApplied) ToolEffect.APPLIED else ToolEffect.NONE,
        )
        if (lastActionName == "screen_wait") return base
        return maybeAttachAfterAction(ScreenAction(lastActionName, buildJsonObject {}), base, beforeBatch)
    }

    private fun defaultBatchStepDelayMs(actionName: String): Long = when (actionName) {
        "screen_wait" -> 0L
        "app_launch" -> 300L
        "screen_swipe", "screen_scroll" -> 180L
        "screen_tap", "screen_tap_element", "screen_long_press", "screen_long_press_element" -> 120L
        else -> 80L
    }

    private suspend fun executeCoordinateGesture(
        action: ScreenAction,
        env: ToolEnv?,
        skipAfterAction: Boolean = false,
    ): ToolResult {
        val (dw, dh) = currentDisplayDimensions()
        val space = action.optionalText("coordinateSpace") ?: "screen"
        val resolvedArgs = try {
            if (action.name == "screen_swipe") {
                val x1 = resolveDisplayCoordinate(action.number("x1"), dw, space)
                val y1 = resolveDisplayCoordinate(action.number("y1"), dh, space)
                val x2 = resolveDisplayCoordinate(action.number("x2"), dw, space)
                val y2 = resolveDisplayCoordinate(action.number("y2"), dh, space)
                buildJsonObject {
                    put("x1", x1); put("y1", y1); put("x2", x2); put("y2", y2)
                    action.optionalNumber("durationMs")?.let { put("durationMs", it) }
                }
            } else {
                val x = resolveDisplayCoordinate(action.number("x"), dw, space)
                val y = resolveDisplayCoordinate(action.number("y"), dh, space)
                buildJsonObject {
                    put("x", x); put("y", y)
                    action.optionalNumber("durationMs")?.let { put("durationMs", it) }
                }
            }
        } catch (e: IllegalArgumentException) {
            return ToolResult(e.message ?: "Invalid screen coordinate", isError = true, effect = ToolEffect.NONE)
        }
        return executeStandard(action.copy(args = resolvedArgs, displayWidth = dw, displayHeight = dh), env, skipAfterAction)
    }

    private suspend fun executeZoom(action: ScreenAction, env: ToolEnv?): ToolResult {
        val (dw, dh) = currentDisplayDimensions()
        val space = action.optionalText("coordinateSpace") ?: "normalized"
        val resolvedArgs = try {
            val x1 = resolveDisplayCoordinate(action.number("x1"), dw, space)
            val y1 = resolveDisplayCoordinate(action.number("y1"), dh, space)
            val x2 = resolveDisplayCoordinate(action.number("x2"), dw, space)
            val y2 = resolveDisplayCoordinate(action.number("y2"), dh, space)
            if (x1 == x2 || y1 == y2) {
                return ToolResult("Zoom region must have non-zero width and height.", isError = true, effect = ToolEffect.NONE)
            }
            buildJsonObject { put("x1", x1); put("y1", y1); put("x2", x2); put("y2", y2) }
        } catch (e: IllegalArgumentException) {
            return ToolResult(e.message ?: "Invalid zoom coordinates", isError = true, effect = ToolEffect.NONE)
        }
        return captureScreen(action.copy(args = resolvedArgs, displayWidth = dw, displayHeight = dh), env)
    }

    private suspend fun captureScreen(action: ScreenAction, env: ToolEnv?): ToolResult {
        val attemptRecovery = !accessibility.ready && !root.ready
        if (attemptRecovery) ensureAccessibilityReady()

        // Prefer Accessibility in-memory takeScreenshot (~80ms, zero su fork or PNG encode)
        // whenever connected; fall back seamlessly to Root screencap if unavailable or rate-limited.
        if (accessibility.ready) {
            var accessResult: ToolResult? = null
            val succeeded = try {
                visibility?.beforeCapture()
                val reply = try {
                    accessibility.execute(action)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    if (root === accessibility) throw error
                    null
                }
                if (reply != null && !reply.unavailableBeforeStart && !reply.result.isError) {
                    return reply.result
                }
                accessResult = reply?.result
                false
            } finally {
                withContext(NonCancellable) { visibility?.afterCapture() }
            }
            if (!succeeded && root === accessibility) {
                return accessResult ?: ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
            }
            // Resolve cold Root availability outside beforeCapture() so any approval prompt stays visible.
            currentCoroutineContext().ensureActive()
            if (rootAvailable(env)) {
                return try {
                    visibility?.beforeCapture()
                    val reply = root.execute(action)
                    if (!reply.unavailableBeforeStart || accessResult == null) reply.result else accessResult
                } finally {
                    withContext(NonCancellable) { visibility?.afterCapture() }
                }
            }
            return accessResult ?: ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
        }

        // Accessibility unavailable -> check cold Root before hiding overlays so approvals remain visible.
        val useRoot = rootAvailable(env)
        return try {
            visibility?.beforeCapture()
            if (useRoot) {
                val reply = root.execute(action)
                if (!reply.unavailableBeforeStart) reply.result
                else executeAccessibilityFallback(action, attemptRecovery)
            } else {
                executeAccessibilityFallback(action, attemptRecovery)
            }
        } finally {
            withContext(NonCancellable) { visibility?.afterCapture() }
        }
    }

    private fun resolveObservationNode(args: JsonObject): Pair<IndexedScreenNode?, ToolResult?> {
        val snap = latestSnapshot.get()
            ?: return null to ToolResult(
                "No active screen observation. Call screen_observe first to obtain node indices and observationId.",
                structured = buildJsonObject { put("code", "NO_OBSERVATION") },
                isError = true,
                effect = ToolEffect.NONE,
            )
        val requestedId = args["observationId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (requestedId.isEmpty() || requestedId != snap.observationId) {
            return null to ToolResult(
                "observationId '$requestedId' is stale or missing (current is '${snap.observationId}'). Re-observe the screen before targeting nodes.",
                structured = buildJsonObject {
                    put("code", "STALE_OBSERVATION")
                    put("currentObservationId", snap.observationId)
                },
                isError = true,
                effect = ToolEffect.NONE,
            )
        }
        val idx = args["index"]?.jsonPrimitive?.intOrNull ?: -1
        val node = snap.nodeAt(idx)
            ?: return null to ToolResult(
                "Node index $idx does not exist in observation '${snap.observationId}'.",
                structured = buildJsonObject { put("code", "INVALID_NODE_INDEX") },
                isError = true,
                effect = ToolEffect.NONE,
            )
        return node to null
    }

    private suspend fun executeElementTouch(
        action: ScreenAction,
        env: ToolEnv?,
        skipAfterAction: Boolean = false,
    ): ToolResult {
        val (indexed, error) = resolveObservationNode(action.args)
        if (error != null) return error
        val n = indexed!!.node
        val targetBounds = if (action.name == "screen_long_press_element") {
            n.longClickBounds ?: n.bounds
        } else {
            n.clickBounds ?: n.bounds
        }
        val (dw, dh) = currentDisplayDimensions()
        val resolvedArgs = buildJsonObject {
            put("x", n.centerX)
            put("y", n.centerY)
            action.optionalNumber("durationMs")?.let { put("durationMs", it) }
        }
        val enriched = action.copy(args = resolvedArgs, targetBounds = targetBounds, displayWidth = dw, displayHeight = dh)
        return executeStandard(enriched, env, skipAfterAction)
    }

    private suspend fun executeScroll(
        action: ScreenAction,
        env: ToolEnv?,
        skipAfterAction: Boolean = false,
    ): ToolResult {
        val (dw, dh) = currentDisplayDimensions()
        var targetBounds: ScreenBounds? = null
        if (action.args.containsKey("index")) {
            val (indexed, error) = resolveObservationNode(action.args)
            if (error != null) return error
            targetBounds = indexed!!.node.scrollBounds ?: indexed.node.bounds
        }
        val enriched = action.copy(targetBounds = targetBounds, displayWidth = dw, displayHeight = dh)
        return executeStandard(enriched, env, skipAfterAction)
    }

    private suspend fun executeInputText(
        action: ScreenAction,
        env: ToolEnv?,
        skipAfterAction: Boolean = false,
    ): ToolResult {
        val (dw, dh) = currentDisplayDimensions()
        var targetBounds: ScreenBounds? = null
        var targetCenter: Pair<Int, Int>? = null
        if (action.args.containsKey("index")) {
            val (indexed, error) = resolveObservationNode(action.args)
            if (error != null) return error
            targetBounds = indexed!!.node.bounds
            targetCenter = indexed.node.centerX to indexed.node.centerY
        }
        val enriched = action.copy(targetBounds = targetBounds, displayWidth = dw, displayHeight = dh)
        val before = latestSnapshot.get()
        val guard = mainScreenGuardProvider()
        val mode = action.optionalText("mode") ?: "replace"
        val submit = action.boolean("submit", false)
        // Prefer Accessibility ACTION_SET_TEXT when targeting a node or appending so the user's
        // clipboard stays untouched and slow Root JVM cold starts are avoided; fall back to Root otherwise.
        val preferAccessibility = targetBounds != null || mode == "append"
        if (preferAccessibility) {
            if (!accessibility.ready) ensureAccessibilityReady()
            var accessReply: ScreenReply? = null
            if (accessibility.ready) {
                accessReply = withSelfInjection(guard) { accessibility.execute(enriched) }
                if (!accessReply.unavailableBeforeStart) {
                    return if (skipAfterAction) accessReply.result
                    else maybeAttachAfterAction(action, accessReply.result, before)
                }
            }
            if (rootAvailable(env)) {
                // Empty append without submit is a true no-op: do not shift focus or touch clipboard.
                if (action.text("text").isEmpty() && mode == "append" && !submit) {
                    return ToolResult(text = "", effect = ToolEffect.NONE)
                }
                if (targetCenter != null) {
                    val tapArgs = buildJsonObject { put("x", targetCenter.first); put("y", targetCenter.second) }
                    val tapReply = try {
                        visibility?.beforeCapture()
                        withSelfInjection(guard) {
                            root.execute(ScreenAction("screen_tap", tapArgs, displayWidth = dw, displayHeight = dh))
                        }
                    } finally {
                        withContext(NonCancellable) { visibility?.afterCapture() }
                    }
                    if (tapReply.result.isError) {
                        return if (tapReply.unavailableBeforeStart) {
                            accessReply?.result ?: ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
                        } else {
                            tapReply.result
                        }
                    }
                    delay(120)
                    val pasteReply = withSelfInjection(guard) { root.execute(enriched) }
                    val finalResult = if (pasteReply.result.isError && pasteReply.result.effect == ToolEffect.NONE) {
                        pasteReply.result.copy(effect = ToolEffect.APPLIED)
                    } else {
                        pasteReply.result
                    }
                    return if (skipAfterAction) finalResult
                    else maybeAttachAfterAction(action, finalResult, before)
                }
                val pasteReply = withSelfInjection(guard) { root.execute(enriched) }
                return if (skipAfterAction) pasteReply.result
                else maybeAttachAfterAction(action, pasteReply.result, before)
            }
            return accessReply?.result ?: ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
        }
        return executeStandard(enriched, env, skipAfterAction)
    }

    private suspend fun observeScreen(action: ScreenAction, env: ToolEnv?): ToolResult {
        val includeTree = action.boolean("includeTree", true)
        val includeScreenshot = action.boolean("includeScreenshot", false)
        val annotate = action.boolean("annotate", true)
        val maxNodes = action.number("maxNodes", SCREEN_OBSERVE_DEFAULT_NODES).coerceIn(1, SCREEN_NODE_LIMIT)
        val (dw, dh) = currentDisplayDimensions()

        var treeResult: CompactTreeResult? = null
        var snapshot: ScreenObservationSnapshot? = null
        var treeStatus = if (includeTree) "unavailable" else "not_requested"

        if (includeTree) {
            if (!accessibility.ready) ensureAccessibilityReady()
            if (accessibility.ready) {
                val collected = runCatching { treeCollector?.invoke(maxNodes) }.getOrNull()
                if (collected != null) {
                    treeResult = collected
                    snapshot = publishTree(collected, dw, dh)
                    treeStatus = if (collected.kept.isEmpty()) "empty" else "available"
                } else {
                    val reply = runCatching {
                        accessibility.execute(ScreenAction("screen_ui_tree", buildJsonObject { put("maxNodes", maxNodes) }))
                    }.getOrNull()
                    val obj = reply?.result?.structured as? JsonObject
                    if (reply != null && !reply.result.isError && obj != null) {
                        snapshot = publishTreeJson(obj, dw, dh)
                        treeStatus = if (snapshot?.nodes.isNullOrEmpty()) "empty" else "available"
                    }
                }
                // Deliberately avoid launching uiautomator dump when Accessibility is connected,
                // because uiautomator suppresses active accessibility services and fails on newer Android builds.
            } else if (rootAvailable(env)) {
                val reply = root.execute(ScreenAction("screen_ui_tree", buildJsonObject { put("maxNodes", maxNodes) }))
                val obj = reply.result.structured as? JsonObject
                if (!reply.result.isError && obj != null) {
                    snapshot = publishTreeJson(obj, dw, dh)
                    treeStatus = if (snapshot?.nodes.isNullOrEmpty()) "empty" else "available"
                }
            }
        }

        var captureResult: ToolResult? = null
        if (includeScreenshot) {
            val marks = if (annotate && snapshot != null) snapshot.nodes else emptyList()
            val captureAction = ScreenAction("screen_capture", buildJsonObject {}, annotateNodes = marks, displayWidth = dw, displayHeight = dh)
            captureResult = captureScreen(captureAction, env)
            if (captureResult.isError && !includeTree) return captureResult
        }

        if (snapshot == null && (captureResult == null || captureResult.isError)) {
            return captureResult ?: ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
        }

        val captureJson = captureResult?.structured as? JsonObject
        val origW = captureJson?.get("originalWidth")?.jsonPrimitive?.intOrNull ?: dw
        val origH = captureJson?.get("originalHeight")?.jsonPrimitive?.intOrNull ?: dh
        val nodesJson = treeResult?.json?.get("nodes") ?: snapshot?.let { snap ->
            compactScreenTreeWithNodes(snap.nodes.map { it.node }, snap.truncated, maxNodes, snap.observationId).json["nodes"]
        } ?: JsonArray(emptyList())

        val combined = buildJsonObject {
            snapshot?.let { put("observationId", it.observationId) }
            put("package", snapshot?.packageName.orEmpty())
            put("displayWidth", origW)
            put("displayHeight", origH)
            put("coordinateSpace", "Use coordinateSpace='normalized' (0..$NORMALIZED_COORD_MAX) from screenshots, or 'screen' from node bounds, or screen_tap_element with index+observationId.")
            put("uiTreeStatus", treeStatus)
            if (includeTree) {
                put("nodes", nodesJson)
                put("truncated", snapshot?.truncated ?: false)
            }
            if (includeScreenshot && captureJson != null) {
                captureJson["width"]?.let { put("imageWidth", it) }
                captureJson["height"]?.let { put("imageHeight", it) }
                captureJson["annotated"]?.let { put("annotated", it) }
                captureJson["protectedBlackScreen"]?.let { put("protectedBlackScreen", it) }
                captureJson["protectedDisplay"]?.let { put("protectedDisplay", it) }
            }
        }
        val base = ToolResult(
            text = captureResult?.text.orEmpty(),
            structured = combined,
            isError = false,
            effect = ToolEffect.NONE,
        )
        val media = captureResult?.content.orEmpty()
        return if (media.isNotEmpty()) base.withContent(media) else base
    }

    private suspend fun executeWait(action: ScreenAction, env: ToolEnv?): ToolResult {
        val waitText = action.optionalText("waitForText")?.trim()?.takeIf { it.isNotEmpty() }
        val waitPkg = action.optionalText("waitForPackage")?.trim()?.takeIf { it.isNotEmpty() }
        val (dw, dh) = currentDisplayDimensions()

        if (waitText == null && waitPkg == null) {
            val durationMs = action.number("durationMs", 1000).coerceIn(100, 10_000).toLong()
            delay(durationMs)
            val snap = collectLightweightObservation(dw, dh)
            return buildWaitResult(matched = true, elapsedMs = durationMs, snap = snap, waitText = null, waitPkg = null)
        }

        val timeoutMs = action.number("timeoutMs", 5000).coerceIn(500, 15_000).toLong()
        val start = System.currentTimeMillis()
        var latest: ScreenObservationSnapshot? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            latest = collectLightweightObservation(dw, dh)
            if (latest != null && matchesWaitCondition(latest, waitText, waitPkg)) {
                return buildWaitResult(true, System.currentTimeMillis() - start, latest, waitText, waitPkg)
            }
            val elapsed = System.currentTimeMillis() - start
            if (elapsed >= timeoutMs) {
                return buildWaitResult(false, elapsed, latest, waitText, waitPkg)
            }
            delay(minOf(150L, timeoutMs - elapsed))
        }
    }

    private fun matchesWaitCondition(
        snap: ScreenObservationSnapshot,
        waitText: String?,
        waitPkg: String?,
    ): Boolean {
        val pkgOk = waitPkg == null || snap.packageName.equals(waitPkg, ignoreCase = true) ||
            snap.packageName.contains(waitPkg, ignoreCase = true)
        val textOk = waitText == null || snap.nodes.any { (_, n) ->
            n.text.contains(waitText, ignoreCase = true) ||
                n.description.contains(waitText, ignoreCase = true) ||
                n.hint.contains(waitText, ignoreCase = true)
        }
        return pkgOk && textOk
    }

    private fun buildWaitResult(
        matched: Boolean,
        elapsedMs: Long,
        snap: ScreenObservationSnapshot?,
        waitText: String?,
        waitPkg: String?,
    ): ToolResult {
        val nodesJson = snap?.let {
            compactScreenTreeWithNodes(it.nodes.map { item -> item.node }, it.truncated, SCREEN_AFTER_ACTION_NODES, it.observationId).json["nodes"]
        } ?: JsonArray(emptyList())
        return ToolResult(
            text = if (matched) "Wait completed." else "Wait timed out after ${elapsedMs}ms without matching target.",
            structured = buildJsonObject {
                put("matched", matched)
                put("elapsedMs", elapsedMs)
                waitText?.let { put("waitForText", it) }
                waitPkg?.let { put("waitForPackage", it) }
                snap?.let {
                    put("observationId", it.observationId)
                    put("package", it.packageName)
                    put("truncated", it.truncated)
                }
                put("nodes", nodesJson)
            },
            effect = ToolEffect.NONE,
        )
    }

    private suspend fun executeStandard(
        action: ScreenAction,
        env: ToolEnv?,
        skipAfterAction: Boolean = false,
    ): ToolResult {
        val before = if (action.writes) latestSnapshot.get() else null
        // Keep the floating task entry available while a cold check waits for approval.
        val attemptRecovery = !root.ready && !accessibility.ready
        val recovered = attemptRecovery && ensureAccessibilityReady()
        val useRoot = if (recovered && accessibility.ready) false else rootAvailable(env)
        // A capsule omitted from a screenshot must not intercept the subsequent tool gesture.
        val hideOverlay = action.name in OVERLAY_HIDDEN_TOOLS
        val result = try {
            if (hideOverlay) visibility?.beforeCapture()
            val guard = if (action.writes) mainScreenGuardProvider() else null
            if (useRoot) {
                val reply = withSelfInjection(guard) { root.execute(action) }
                if (!reply.unavailableBeforeStart) reply.result
                else executeAccessibilityFallback(action, attemptRecovery)
            } else {
                executeAccessibilityFallback(action, attemptRecovery)
            }
        } finally {
            if (hideOverlay) withContext(NonCancellable) { visibility?.afterCapture() }
        }
        return if (skipAfterAction || !action.writes) result else maybeAttachAfterAction(action, result, before)
    }

    private suspend fun executeAccessibilityFallback(action: ScreenAction, attemptRecovery: Boolean): ToolResult {
        currentCoroutineContext().ensureActive()
        if (!accessibility.ready && !attemptRecovery) ensureAccessibilityReady()
        val guard = if (action.writes) mainScreenGuardProvider() else null
        if (accessibility.ready) return withSelfInjection(guard) { accessibility.execute(action).result }
        return ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
    }

    private suspend fun awaitSettledObservation(
        actionName: String,
        policy: ScreenAfterActionPolicy,
        before: ScreenObservationSnapshot?,
        dw: Int,
        dh: Int,
    ): ScreenObservationSnapshot? {
        val maxSettleMs = policy.settleDelayMs(actionName).coerceAtLeast(0L)
        if (maxSettleMs == 0L) return collectLightweightObservation(dw, dh)
        val initialMs = policy.initialDelayMs(actionName).coerceIn(0L, maxSettleMs)
        if (!accessibility.ready) {
            // No Accessibility tree available to poll; keep a brief settle instead of sleeping the full max window.
            val briefMs = minOf(maxSettleMs, maxOf(initialMs, 120L))
            if (briefMs > 0L) delay(briefMs)
            return null
        }
        if (initialMs > 0L) delay(initialMs)
        var elapsed = initialMs
        if (before == null || before.nodes.isEmpty()) {
            return collectLightweightObservation(dw, dh)
        }
        val pollMs = policy.pollIntervalMs(actionName).coerceAtLeast(25L)
        while (true) {
            currentCoroutineContext().ensureActive()
            val after = collectLightweightObservation(dw, dh)
            if (after != null && after.signature != before.signature) {
                val pkgChanged = before.packageName.isNotBlank() && after.packageName != before.packageName
                val breath = minOf(if (pkgChanged) 70L else 40L, (maxSettleMs - elapsed).coerceAtLeast(0L))
                if (breath > 0L) {
                    delay(breath)
                    return collectLightweightObservation(dw, dh) ?: after
                }
                return after
            }
            if (elapsed >= maxSettleMs) return after
            val step = minOf(pollMs, maxSettleMs - elapsed)
            delay(step)
            elapsed += step
        }
    }

    private suspend fun maybeAttachAfterAction(
        action: ScreenAction,
        result: ToolResult,
        before: ScreenObservationSnapshot?,
    ): ToolResult {
        val policy = afterActionPolicy ?: return result
        if (!policy.enabled || result.isError || result.effect != ToolEffect.APPLIED) {
            if (action.writes) latestSnapshot.set(null)
            return result
        }
        val (dw, dh) = currentDisplayDimensions()
        val after = awaitSettledObservation(action.name, policy, before, dw, dh)
        if (after == null) {
            latestSnapshot.set(null)
            return result
        }
        val diff = computeScreenDiff(before, after)
        val stagnant = if (diff.screenChanged == false) consecutiveStagnant.incrementAndGet() else {
            consecutiveStagnant.set(0)
            0
        }
        val afterNodes = compactScreenTreeWithNodes(
            after.nodes.map { it.node },
            after.truncated,
            SCREEN_AFTER_ACTION_NODES,
            after.observationId,
        ).json["nodes"] ?: JsonArray(emptyList())

        val launchConfirmed = if (action.name == "app_launch") {
            val expectedPkg = action.optionalText("packageName")
            if (expectedPkg != null && after.packageName.equals(expectedPkg, ignoreCase = true)) "confirmed" else "unconfirmed"
        } else null

        val note = when {
            stagnant >= 2 -> "Screen has NOT changed for $stagnant consecutive actions. Do NOT repeat the same action; call screen_observe(includeScreenshot=true) to inspect visually, try a different target, scroll, zoom, or go back."
            diff.screenChanged == false -> "No visible UI change detected after action; verify before retrying or try a different target/approach."
            else -> "Action applied. Use after.observationId and after.nodes to continue without an extra screen_observe call unless you need more nodes or a screenshot."
        }

        val existingStructured = result.structured as? JsonObject
        val merged = buildJsonObject {
            existingStructured?.forEach { (k, v) -> put(k, v) }
            if (action.name == "screen_scroll") {
                if (existingStructured?.containsKey("direction") != true) {
                    action.optionalText("direction")?.let { put("direction", it) }
                }
                if (existingStructured?.containsKey("amount") != true) {
                    put("amount", action.optionalText("amount") ?: "page")
                }
                if (existingStructured?.containsKey("moved") != true) {
                    diff.screenChanged?.let { put("moved", it) }
                }
                if (existingStructured?.containsKey("atBoundary") != true) {
                    put("atBoundary", diff.screenChanged == false)
                }
            }
            launchConfirmed?.let { put("launchStatus", it) }
            putJsonObject("after") {
                put("observationId", after.observationId)
                put("package", after.packageName)
                diff.screenChanged?.let { put("screenChanged", it) }
                diff.packageChanged?.let { put("packageChanged", it) }
                if (stagnant > 0) put("stagnantCount", stagnant)
                put("truncated", after.truncated)
                put("nodes", afterNodes)
                put("note", note)
            }
        }
        return ToolResult(text = result.text, structured = merged, isError = false, effect = result.effect)
            .let { if (result.content.isNotEmpty()) it.withContent(result.content) else it }
    }

    private suspend fun collectLightweightObservation(displayW: Int, displayH: Int): ScreenObservationSnapshot? {
        if (!accessibility.ready) return null
        val direct = runCatching { treeCollector?.invoke(SCREEN_AFTER_ACTION_NODES) }.getOrNull()
        if (direct != null) return publishTree(direct, displayW, displayH)
        val reply = runCatching {
            accessibility.execute(ScreenAction("screen_ui_tree", buildJsonObject { put("maxNodes", SCREEN_AFTER_ACTION_NODES) }))
        }.getOrNull() ?: return null
        val obj = reply.result.structured as? JsonObject ?: return null
        if (reply.result.isError) return null
        return publishTreeJson(obj, displayW, displayH)
    }

    private suspend fun readTree(action: ScreenAction, env: ToolEnv?): ToolResult {
        val (dw, dh) = currentDisplayDimensions()
        if (!accessibility.ready) ensureAccessibilityReady()
        // Reading the in-memory tree is cheap and has no action to replay on fallback.
        val reply = if (accessibility.ready) try {
            accessibility.execute(action)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } else null
        val obj = reply?.result?.structured as? JsonObject
        val nodes = obj?.get("nodes") as? JsonArray
        if (reply != null && !reply.unavailableBeforeStart && !reply.result.isError && !nodes.isNullOrEmpty()) {
            publishTreeJson(obj, dw, dh)
            return reply.result
        }
        // execute() returns only once the previous worker and its cleanup have exited.
        currentCoroutineContext().ensureActive()
        if (rootAvailable(env)) {
            val rootResult = root.execute(action).result
            (rootResult.structured as? JsonObject)?.let { if (!rootResult.isError) publishTreeJson(it, dw, dh) }
            return rootResult
        }
        return reply?.result ?: ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
    }

    companion object {
        private val OVERLAY_HIDDEN_TOOLS = setOf(
            "screen_capture",
            "screen_zoom",
            "screen_tap",
            "screen_long_press",
            "screen_swipe",
            "screen_tap_element",
            "screen_long_press_element",
            "screen_scroll",
        )
    }
}

internal fun unavailableScreenReply(message: String) = ScreenReply(
    ToolResult(message, isError = true, effect = ToolEffect.NONE), unavailableBeforeStart = true,
)
