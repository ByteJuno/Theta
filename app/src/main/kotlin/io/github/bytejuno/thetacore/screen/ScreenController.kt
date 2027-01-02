package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenControlRoutes
import io.github.bytejuno.thetacore.screen.virtualdisplay.screenHandoffResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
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
    val mayAutoCapture: Boolean = false,
    val localOcr: LocalScreenOcr? = null,
    val targetEditor: ScreenNode? = null,
    val batchPackage: String? = null,
    val checkBatchFocus: Boolean = false,
    val skillStep: Boolean = false,
    val uniqueLabel: String? = null,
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
    private val controlRoutes: ScreenControlRoutes? = null,
    private val activityProvider: () -> ScreenActivity? = { null },
    private val confirmRoot: suspend (ToolEnv) -> Boolean = { false },
) {
    private val latestSnapshot = AtomicReference<ScreenObservationSnapshot?>(null)
    private val consecutiveStagnant = AtomicInteger(0)
    private var activityStart: Pair<ScreenActivity, Long>? = null
    private fun markDispatch() {
        activityStart = activityProvider()?.let { it to it.sequence() }
    }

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

    private suspend fun blocked(env: ToolEnv?, writes: Boolean = true) =
        env != null && controlRoutes?.canDispatch(env.runId, writes, currentCoroutineContext()[ScreenControlRoutes.Action]) == false

    // No need to wait out a long idle interval while the user is asking for control.
    private suspend fun screenDelay(ms: Long) {
        if (controlRoutes == null) delay(ms)
        else withTimeoutOrNull(ms) { controlRoutes.active.first { it.pauses.isNotEmpty() } }
    }

    suspend fun execute(action: ScreenAction, env: ToolEnv? = null): ToolResult {
        currentCoroutineContext().ensureActive()
        val routes = controlRoutes
        val owner = env?.let { routes?.executionId(it.runId) }
        if (routes != null && owner != null && owner in routes.active.value.pauses) return screenHandoffResult()
        preferredRoute?.execute(action, env)?.let { return it }
        if (routes == null || env == null) return executeHere(action, env)
        val admission = routes.beginAction(env.runId, action.writes, owner) ?: return screenHandoffResult()
        var observed = false
        var appliedMainInput = false
        try {
            if (routes.needsObservation(env.runId)) clearSnapshot()
            val result = withContext(admission) { executeHere(action, env) }
            appliedMainInput = action.writes && !result.isError && result.effect == ToolEffect.APPLIED
            if (!result.isError && action.name in setOf("screen_observe", "screen_capture", "screen_ui_tree")) {
                val data = result.structured as? JsonObject
                val protected = data?.get("protectedBlackScreen") == JsonPrimitive(true) ||
                    data?.get("protectedDisplay") == JsonPrimitive(true)
                observed = !protected && (latestSnapshot.get()?.nodes?.isNotEmpty() == true ||
                    (data?.get("ocrLines") as? JsonArray)?.isNotEmpty() == true ||
                    result.content.any { it is ToolContent.Media && it.kind == ToolMediaKind.IMAGE })
            }
            return result
        } finally {
            routes.endAction(admission, observed, appliedMainInput)
        }
    }

    private suspend fun executeHere(action: ScreenAction, env: ToolEnv?): ToolResult = when (action.name) {
        "screen_ui_tree" -> readTree(action, env)
        "screen_observe" -> observeScreen(action, env)
        "screen_capture" -> captureScreen(action, env)
        "screen_zoom" -> executeZoom(action, env)
        "screen_wait" -> executeWait(action, env)
        "screen_actions" -> executeBatch(action, env)
        "screen_tap_element", "screen_long_press_element", "screen_scroll" -> executeIndexedOrScroll(action, env)
        "screen_input_text" -> executeInputText(action, env)
        "screen_tap", "screen_long_press", "screen_swipe" -> executeCoordinateGesture(action, env)
        else -> executeStandard(action, env)
    }

    private suspend fun executeSingleInBatch(action: ScreenAction, env: ToolEnv?): ToolResult = when (action.name) {
        "screen_wait" -> executeWait(action, env)
        "screen_tap_text" -> tapUniqueLabel(action, env)
        "screen_tap_element", "screen_long_press_element", "screen_scroll" -> executeIndexedOrScroll(action, env, skipAfterAction = true)
        "screen_input_text" -> executeInputText(action, env, skipAfterAction = true)
        "screen_tap", "screen_long_press", "screen_swipe" -> executeCoordinateGesture(action, env, skipAfterAction = true)
        else -> executeStandard(action, env, skipAfterAction = true)
    }

    private suspend fun tapUniqueLabel(action: ScreenAction, env: ToolEnv?): ToolResult {
        val tree = collectSafely(SCREEN_NODE_LIMIT) ?: return staleTarget()
        if (tree.packageName.isBlank() || action.batchPackage?.let { it != tree.packageName } == true) return staleTarget()
        val label = action.text("label").trim()
        val target = tree.uniqueButton(label) ?: return staleTarget()
        val (dw, dh) = currentDisplayDimensions()
        val snapshot = publishTree(tree, dw, dh)
        return executeIndexedOrScroll(ScreenAction("screen_tap_element", buildJsonObject {
            put("index", target.index)
            put("observationId", snapshot.observationId)
        }, uniqueLabel = label, skillStep = action.skillStep), env, skipAfterAction = true)
    }

    private fun CompactTreeResult.uniqueButton(label: String): IndexedScreenNode? =
        if (truncated || containsPassword) null else kept.singleOrNull { (_, n) ->
            n.packageName == packageName && n.visible && n.enabled && !n.editable && !n.password &&
                (n.clickable || n.clickBounds != null) && (n.text.trim() == label || n.description.trim() == label)
        }

    private suspend fun collectSafely(maxNodes: Int): CompactTreeResult? = try {
        treeCollector?.invoke(maxNodes)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun checkBatchTarget(action: ScreenAction): Boolean {
        if (!action.checkBatchFocus && action.batchPackage == null) return true
        val tree = collectSafely(SCREEN_NODE_LIMIT) ?: return false
        if (tree.packageName.isBlank() || action.batchPackage != null && tree.packageName != action.batchPackage) return false
        if (action.skillStep && (tree.containsPassword || tree.truncated)) return false
        if (!action.checkBatchFocus) return true
        val editor = tree.kept.singleOrNull { it.node.focused && it.node.editable }?.node ?: return false
        return editor.packageName == tree.packageName && !editor.password && editor.enabled && editor.visible
    }

    private suspend fun executeBatch(action: ScreenAction, env: ToolEnv?): ToolResult {
        val steps = action.args["steps"] as? JsonArray
            ?: return ToolResult("Missing steps array for screen_actions.", isError = true, effect = ToolEffect.NONE)
        if (steps.isEmpty()) {
            return ToolResult("screen_actions requires at least 1 step.", isError = true, effect = ToolEffect.NONE)
        }
        val beforeBatch = latestSnapshot.get()
        val skillPackage = action.optionalText("skillPackage")
        var expectedPackage = beforeBatch?.packageName?.takeIf { it.isNotBlank() }
        val firstAction = steps.first().jsonObject.getValue("action").jsonPrimitive.content
        // A raw tap can open another app. Bind subsequent writes even without an earlier observation.
        if (expectedPackage == null && firstAction != "app_launch" && firstAction != "screen_wait" &&
            steps.drop(1).any { it.jsonObject["action"] != JsonPrimitive("screen_wait") }) {
            expectedPackage = collectSafely(1)?.packageName?.takeIf { it.isNotBlank() }
        }
        var beforeLast = beforeBatch
        var anyApplied = false
        var completed = 0
        var lastAction: ScreenAction? = null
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
                if (subName == "screen_wait" && skillPackage != null) {
                    put("waitForPackage", skillPackage)
                } else if (subName == "screen_wait" && lastAction?.name == "app_launch" &&
                    "waitForText" in stepObj && "waitForPackage" !in stepObj) {
                    put("waitForPackage", lastAction.text("packageName"))
                }
            }
            beforeLast = latestSnapshot.get()
            val checkFocus = subName == "screen_input_text" && "index" !in subArgs ||
                subName == "screen_key" && subArgs["key"] == JsonPrimitive("enter")
            val subAction = ScreenAction(
                subName, subArgs,
                batchPackage = when {
                    subName == "screen_wait" || subName == "app_launch" -> null
                    idx > 0 -> expectedPackage.orEmpty() // No verifiable origin means no dependent write.
                    else -> expectedPackage
                },
                checkBatchFocus = checkFocus,
                skillStep = skillPackage != null,
            )
            val stepRes = if (blocked(env)) screenHandoffResult() else executeSingleInBatch(subAction, env)
            val stepData = stepRes.structured as? JsonObject
            val waitMissed = subName == "screen_wait" && !stepRes.isError && stepData?.get("matched") != JsonPrimitive(true)
            val submitFailed = subName == "screen_input_text" && subAction.boolean("submit") &&
                stepData?.get("submitted") == JsonPrimitive(false)
            val unknown = subAction.writes && (stepRes.effect == ToolEffect.UNKNOWN || stepRes.effect == null)
            if (stepRes.effect == ToolEffect.APPLIED) anyApplied = true
            lastAction = subAction
            lastStepResult = stepRes

            if (stepRes.isError || waitMissed || unknown || submitFailed) {
                if (subAction.writes) latestSnapshot.set(null)
                val reason = when {
                    waitMissed -> stepRes.text.ifBlank { "Wait condition was not met." }
                    submitFailed -> "Text was entered but the editor did not accept submit."
                    unknown -> "Action outcome is unknown. Inspect the screen before continuing."
                    else -> stepRes.text.ifBlank { "Batch stopped at step $idx ($subName)." }
                }
                stepReports += buildJsonObject {
                    put("step", idx)
                    put("action", subName)
                    put("ok", false)
                    put("error", reason)
                }
                val finalEffect = when {
                    unknown -> ToolEffect.UNKNOWN
                    anyApplied || stepRes.effect == ToolEffect.APPLIED -> ToolEffect.APPLIED
                    else -> ToolEffect.NONE
                }
                val (dw, dh) = currentDisplayDimensions()
                val afterFailure = when {
                    waitMissed -> latestSnapshot.get()?.takeIf { stepData?.get("observationId") == JsonPrimitive(it.observationId) }
                    settleEnabled && !blocked(env, writes = false) -> collectLightweightObservation(dw, dh)
                    else -> null
                }
                val structured = buildJsonObject {
                    put("completedSteps", completed)
                    put("totalSteps", steps.size)
                    put("failedStep", idx)
                    if (waitMissed) {
                        put("matched", false)
                        put("code", "WAIT_TIMEOUT")
                        stepData?.get("elapsedMs")?.let { put("elapsedMs", it) }
                    } else {
                        stepData?.get("code")?.let { put("code", it) }
                    }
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
                    text = reason,
                    structured = structured,
                    isError = true,
                    effect = finalEffect,
                )
            }

            completed++
            when (subName) {
                "app_launch" -> expectedPackage = subAction.text("packageName")
                "screen_wait" -> expectedPackage = subAction.optionalText("waitForPackage")?.trim()
                    ?: expectedPackage ?: stepData?.get("package")?.jsonPrimitive?.contentOrNull
            }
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
                if (gap > 0L) screenDelay(gap)
            }
        }

        val summary = buildJsonObject {
            put("completedSteps", completed)
            put("totalSteps", steps.size)
            put("steps", JsonArray(stepReports))
            if (lastAction?.name == "screen_wait") {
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
        val finalAction = checkNotNull(lastAction)
        if (finalAction.name == "screen_wait") return base
        return maybeAttachAfterAction(finalAction, base, beforeLast)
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
                else executeAccessibilityFallback(action, attemptRecovery, env)
            } else {
                executeAccessibilityFallback(action, attemptRecovery, env)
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

    private fun staleTarget(): ToolResult {
        clearSnapshot()
        return ToolResult(
            "Target changed or cannot be verified. Call screen_observe again before acting.",
            structured = buildJsonObject { put("code", "STALE_TARGET") },
            isError = true, effect = ToolEffect.NONE,
        )
    }

    private suspend fun freshTarget(action: ScreenAction): ScreenNode? {
        val old = latestSnapshot.get() ?: return null
        if (old.observationId != action.optionalText("observationId")?.trim()) return null
        val original = old.nodeAt(action.number("index"))?.node ?: return null
        // The same collector is scoped to Display 0 or to the leased virtual display.
        // A disconnected reader must never turn an old index into an unchecked tap.
        val fresh = collectSafely(SCREEN_NODE_LIMIT) ?: return null
        currentCoroutineContext().ensureActive()
        val (width, height) = currentDisplayDimensions()
        if (old !== latestSnapshot.get()) return null
        val confirmed = old.confirmTarget(original, fresh, width, height) ?: return null
        if (action.uniqueLabel != null && fresh.uniqueButton(action.uniqueLabel)?.node != confirmed) return null
        return confirmed
    }

    private suspend fun prepareGesture(action: ScreenAction): ScreenAction? {
        if ("index" !in action.args) return action.takeIf { checkBatchTarget(it) }
        val n = freshTarget(action) ?: return null
        if (action.name == "screen_scroll") return action.copy(targetBounds = n.scrollBounds ?: n.bounds)
        val target = if (action.name == "screen_long_press_element") n.longClickBounds else n.clickBounds
        val args = buildJsonObject {
            put("x", n.centerX)
            put("y", n.centerY)
            action.optionalNumber("durationMs")?.let { put("durationMs", it) }
        }
        return action.copy(args = args, targetBounds = target ?: n.bounds)
    }

    private suspend fun executeIndexedOrScroll(
        action: ScreenAction,
        env: ToolEnv?,
        skipAfterAction: Boolean = false,
    ): ToolResult {
        if ("index" in action.args) resolveObservationNode(action.args).second?.let { return it }
        val (dw, dh) = currentDisplayDimensions()
        return executeStandard(action.copy(displayWidth = dw, displayHeight = dh), env, skipAfterAction)
    }

    private suspend fun executeInputText(
        action: ScreenAction,
        env: ToolEnv?,
        skipAfterAction: Boolean = false,
    ): ToolResult {
        val (dw, dh) = currentDisplayDimensions()
        val targeted = "index" in action.args
        if (targeted) resolveObservationNode(action.args).second?.let { return it }
        val enriched = action.copy(displayWidth = dw, displayHeight = dh)
        val before = latestSnapshot.get()
        val mode = action.optionalText("mode") ?: "replace"
        val submit = action.boolean("submit", false)
        // Prefer Accessibility ACTION_SET_TEXT when targeting a node or appending so the user's
        // clipboard stays untouched and slow Root JVM cold starts are avoided; fall back to Root otherwise.
        val preferAccessibility = targeted || mode == "append"
        if (preferAccessibility) {
            if (!accessibility.ready) ensureAccessibilityReady()
            var accessReply: ScreenReply? = null
            if (accessibility.ready) {
                val checked = if (targeted) {
                    val editor = freshTarget(action)?.takeIf { it.editable && !it.password } ?: return staleTarget()
                    enriched.copy(targetBounds = editor.bounds, targetEditor = editor)
                } else if (checkBatchTarget(enriched)) enriched else return staleTarget()
                markDispatch()
                if (blocked(env)) return screenHandoffResult()
                accessReply = accessibility.execute(checked)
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
                if (targeted) {
                    val tapReply = try {
                        visibility?.beforeCapture()
                        val editor = freshTarget(action)?.takeIf { it.editable && !it.password } ?: return staleTarget()
                        val tapArgs = buildJsonObject { put("x", editor.centerX); put("y", editor.centerY) }
                        if (blocked(env)) return screenHandoffResult()
                        root.execute(ScreenAction("screen_tap", tapArgs, displayWidth = dw, displayHeight = dh))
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
                    if (freshTarget(action)?.focused != true) return staleTarget().copy(effect = ToolEffect.APPLIED)
                    markDispatch()
                    if (blocked(env)) return screenHandoffResult().copy(effect = ToolEffect.APPLIED)
                    val pasteReply = root.execute(enriched)
                    val finalResult = if (pasteReply.result.isError && pasteReply.result.effect == ToolEffect.NONE) {
                        pasteReply.result.copy(effect = ToolEffect.APPLIED)
                    } else {
                        pasteReply.result
                    }
                    return if (skipAfterAction) finalResult
                    else maybeAttachAfterAction(action, finalResult, before)
                }
                if (!checkBatchTarget(enriched)) return staleTarget()
                markDispatch()
                if (blocked(env)) return screenHandoffResult()
                val pasteReply = root.execute(enriched)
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
                val collected = collectSafely(maxNodes)
                if (collected != null) {
                    treeResult = collected
                    snapshot = publishTree(collected, dw, dh)
                    treeStatus = if (collected.kept.isEmpty()) "empty" else "available"
                } else {
                    val reply = readAccessibleTree(maxNodes)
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

        val autoCapture = action.mayAutoCapture && env?.unattended == false && includeTree &&
            "includeScreenshot" !in action.args && treeResult != null && treeResult.kept.isEmpty() &&
            !treeResult.truncated && !treeResult.containsPassword && accessibility.ready
        val reader = action.localOcr?.takeIf {
            env?.unattended == false && treeResult?.needsLocalText() == true && accessibility.ready &&
                "includeScreenshot" !in action.args
        }
        var captureResult: ToolResult? = null
        if (includeScreenshot || autoCapture || reader != null) {
            val marks = if (includeScreenshot && annotate && snapshot != null) snapshot.nodes else emptyList()
            val captureAction = ScreenAction("screen_capture", buildJsonObject {}, annotateNodes = marks, displayWidth = dw, displayHeight = dh)
            captureResult = if (autoCapture || reader != null) {
                // An implicit screenshot may only use the current display backend.
                try {
                    visibility?.beforeCapture()
                    accessibility.execute(captureAction).result
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // Let the virtual session retire a broken connection before its next command.
                    if (error is io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayFailure &&
                        !error.connectionUsable) throw error
                    ToolResult("Automatic screenshot unavailable.", isError = true, effect = ToolEffect.NONE)
                } finally {
                    withContext(NonCancellable) { visibility?.afterCapture() }
                }
            } else captureScreen(captureAction, env)
            if (captureResult.isError && !includeTree) return captureResult
        }

        if (snapshot == null && (captureResult == null || captureResult.isError)) {
            return captureResult ?: ToolResult(unavailableMessage(), isError = true, effect = ToolEffect.NONE)
        }

        val captureJson = captureResult?.structured as? JsonObject
        val protected = captureJson?.get("protectedBlackScreen") == JsonPrimitive(true) ||
            captureJson?.get("protectedDisplay") == JsonPrimitive(true)
        val localImage = (captureResult?.content?.singleOrNull() as? ToolContent.Media)
            ?.takeIf { !protected && !captureResult.isError && it.kind == ToolMediaKind.IMAGE }
        if ((reader != null || autoCapture) && localImage != null) {
            val current = collectSafely(maxNodes)
            if (current == null || current.truncated || current.containsPassword || treeResult == null ||
                current.packageName != treeResult.packageName || current.kept != treeResult.kept ||
                currentDisplayDimensions() != (dw to dh)) return staleTarget()
        }
        val origW = captureJson?.get("originalWidth")?.jsonPrimitive?.intOrNull ?: dw
        val origH = captureJson?.get("originalHeight")?.jsonPrimitive?.intOrNull ?: dh
        val recognized = if (reader == null || localImage == null) null else try {
            withTimeoutOrNull(4_000) { reader.read(localImage.bytes, origW, origH) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        // A frame taken only for OCR must never enter the session or the provider request.
        val media = if (includeScreenshot || (autoCapture && reader == null && localImage != null))
            captureResult?.content.orEmpty() else emptyList()
        val nodesJson = treeResult?.json?.get("nodes") ?: snapshot?.let { snap ->
            compactScreenTreeWithNodes(snap.nodes.map { it.node }, snap.truncated, maxNodes, snap.observationId).json["nodes"]
        } ?: JsonArray(emptyList())

        if (snapshot == null) latestSnapshot.set(null)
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
            if (reader != null && !protected) {
                if (recognized == null) put("ocrUnavailable", true) else put("ocrLines", recognized)
            }
            if (autoCapture) put("autoScreenshot", media.isNotEmpty())
            if (captureResult?.isError == true) put("screenshotUnavailable", true)
            if ((includeScreenshot || autoCapture || reader != null) && captureJson != null) {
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
        return if (media.isNotEmpty()) base.withContent(media) else base
    }

    private suspend fun executeWait(action: ScreenAction, env: ToolEnv?): ToolResult {
        val waitText = action.optionalText("waitForText")?.trim()?.takeIf { it.isNotEmpty() }
        val waitPkg = action.optionalText("waitForPackage")?.trim()?.takeIf { it.isNotEmpty() }
        val (dw, dh) = currentDisplayDimensions()

        if (waitText == null && waitPkg == null) {
            val durationMs = action.number("durationMs", 1000).coerceIn(100, 10_000).toLong()
            screenDelay(durationMs)
            if (blocked(env, writes = false)) return screenHandoffResult()
            val snap = collectLightweightObservation(dw, dh)
            return buildWaitResult(matched = true, elapsedMs = durationMs, snap = snap, waitText = null, waitPkg = null)
        }

        val timeoutMs = action.number("timeoutMs", 5000).coerceIn(500, 15_000).toLong()
        val start = System.nanoTime() / 1_000_000L
        var latest: ScreenObservationSnapshot? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            if (blocked(env, writes = false)) return screenHandoffResult()
            latest = if (action.skillStep) {
                val tree = collectSafely(SCREEN_NODE_LIMIT)
                if (tree != null && (tree.containsPassword || tree.truncated)) return staleTarget()
                tree?.let { publishTree(it, dw, dh) }
            } else collectLightweightObservation(dw, dh)
            if (latest != null && matchesWaitCondition(latest, waitText, waitPkg, action.skillStep)) {
                return buildWaitResult(true, System.nanoTime() / 1_000_000L - start, latest, waitText, waitPkg)
            }
            val elapsed = System.nanoTime() / 1_000_000L - start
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
        exact: Boolean,
    ): Boolean {
        val pkgOk = waitPkg == null || snap.packageName == waitPkg
        val textOk = waitText == null || snap.nodes.any { (_, n) ->
            !n.password && if (exact) {
                n.packageName == waitPkg && !n.editable && (n.text.trim() == waitText || n.description.trim() == waitText)
            } else {
                n.text.contains(waitText, ignoreCase = true) || n.description.contains(waitText, ignoreCase = true) ||
                    n.hint.contains(waitText, ignoreCase = true)
            }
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
        var dispatched = action
        val result = try {
            if (hideOverlay) visibility?.beforeCapture()
            dispatched = prepareGesture(action) ?: return staleTarget()
            if (blocked(env, action.writes)) return screenHandoffResult()
            if (action.writes) markDispatch()
            if (useRoot) {
                val reply = root.execute(dispatched)
                if (!reply.unavailableBeforeStart) reply.result
                else {
                    dispatched = prepareGesture(action) ?: return staleTarget()
                    executeAccessibilityFallback(dispatched, attemptRecovery, env)
                }
            } else {
                executeAccessibilityFallback(dispatched, attemptRecovery, env)
            }
        } finally {
            if (hideOverlay) withContext(NonCancellable) { visibility?.afterCapture() }
        }
        return if (skipAfterAction || !action.writes) result else maybeAttachAfterAction(dispatched, result, before)
    }

    private suspend fun executeAccessibilityFallback(action: ScreenAction, attemptRecovery: Boolean, env: ToolEnv?): ToolResult {
        currentCoroutineContext().ensureActive()
        if (!accessibility.ready && !attemptRecovery) ensureAccessibilityReady()
        if (blocked(env, action.writes)) return screenHandoffResult()
        if (accessibility.ready) return accessibility.execute(action).result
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
        val activity = activityStart
        if (activity != null && activity.first === activityProvider()) {
            val quietMs = when (actionName) {
                "screen_swipe", "screen_scroll" -> 110L
                "app_launch" -> 130L
                "screen_input_text" -> 60L
                else -> 80L
            }
            activity.first.awaitQuiet(activity.second, initialMs, maxSettleMs, quietMs)
            return collectLightweightObservation(dw, dh)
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
            if (after != null && computeScreenDiff(before, after).screenChanged == true) {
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
            if (expectedPkg != null && after.packageName == expectedPkg) "confirmed" else "unconfirmed"
        } else null

        val note = when {
            stagnant >= 2 -> "Screen has NOT changed for $stagnant consecutive actions. Do NOT repeat the same action; call screen_observe(includeScreenshot=true) to inspect visually, try a different target, scroll, zoom, or go back."
            diff.screenChanged == false -> "No visible UI change detected after action; verify before retrying or try a different target/approach."
            diff.screenChanged == null -> "UI change is unverified. Check the returned nodes before continuing or retrying."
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
                val event = activityStart?.takeIf { it.first === activityProvider() }?.let { it.first.scrollSince(it.second) }
                val evidence = scrollEvidence(before, after, action, event)
                put("scrollEvidence", evidence.name.lowercase())
                when (evidence) {
                    ScrollEvidence.MOVED -> put("moved", true)
                    ScrollEvidence.UNCHANGED -> put("moved", false)
                    ScrollEvidence.OPPOSITE -> put("directionMismatch", true)
                    ScrollEvidence.UNVERIFIED -> Unit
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

    private suspend fun readAccessibleTree(limit: Int): ScreenReply? = try {
        accessibility.execute(ScreenAction("screen_ui_tree", buildJsonObject { put("maxNodes", limit) }))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun collectLightweightObservation(displayW: Int, displayH: Int): ScreenObservationSnapshot? {
        if (!accessibility.ready) return null
        val direct = collectSafely(SCREEN_AFTER_ACTION_NODES)
        if (direct != null) return publishTree(direct, displayW, displayH)
        val reply = readAccessibleTree(SCREEN_AFTER_ACTION_NODES) ?: return null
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
