package io.github.bytejuno.thetacore.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executor

private const val MAX_TREE_DEPTH = 32

/** Enabled only by the user's Android Accessibility settings; never starts an enable prompt. */
class ThetaAccessibilityService : AccessibilityService() {
    companion object {
        private val readinessState = MutableStateFlow(false)
        internal val readiness = readinessState.asStateFlow()
        private val connectionGenerationState = MutableStateFlow(0L)
        internal val connectionGeneration = connectionGenerationState.asStateFlow()
        @Volatile internal var connected: ThetaAccessibilityService? = null
            private set(value) { field = value; readinessState.value = value != null }
        private val foregroundListeners = CopyOnWriteArraySet<(String) -> Unit>()

        internal fun addForegroundListener(listener: (String) -> Unit) { foregroundListeners.add(listener) }
        internal fun removeForegroundListener(listener: (String) -> Unit) { foregroundListeners.remove(listener) }
    }
    private val activity = java.util.concurrent.ConcurrentHashMap<Int, ScreenActivity>()
    internal fun activityFor(displayId: Int): ScreenActivity {
        // A recreated virtual display has a new id. Keep only it and the main display.
        if (displayId != Display.DEFAULT_DISPLAY && displayId !in activity.keys) {
            activity.keys.removeAll { it != Display.DEFAULT_DISPLAY && it != displayId }
        }
        return activity.computeIfAbsent(displayId) { ScreenActivity() }
    }

    override fun onServiceConnected() {
        connected = this
        connectionGenerationState.value += 1
        (application as? io.github.bytejuno.thetacore.ThetaApplication)?.quickFloatingBall?.refresh()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventPackage = event.packageName?.toString()
        if (eventPackage != packageName) activity[event.displayId]?.let { counter ->
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
                counter.scrolled(event.windowId, eventPackage.orEmpty(), event.scrollDeltaX, event.scrollDeltaY)
            } else counter.changed()
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || foregroundListeners.isEmpty()) return
        val pkg = eventPackage?.takeIf { it.isNotBlank() && it != packageName } ?: return
        foregroundListeners.forEach { listener -> runCatching { listener(pkg) } }
    }
    override fun onInterrupt() = Unit
    override fun onUnbind(intent: Intent?): Boolean {
        if (connected === this) {
            connected = null
            (application as? io.github.bytejuno.thetacore.ThetaApplication)?.quickFloatingBall?.refresh()
        }
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        if (connected === this) {
            connected = null
            (application as? io.github.bytejuno.thetacore.ThetaApplication)?.quickFloatingBall?.refresh()
        }
        super.onDestroy()
    }

    internal suspend fun execute(action: ScreenAction): ScreenReply {
        currentCoroutineContext().ensureActive()
        return try {
            when (action.name) {
                "screen_capture" -> capture(action.annotateNodes)
                "screen_zoom" -> zoom(
                    action.number("x1"), action.number("y1"),
                    action.number("x2"), action.number("y2"),
                )
                "screen_ui_tree" -> tree(action.number("maxNodes", SCREEN_NODE_LIMIT))
                "screen_tap", "screen_long_press", "screen_swipe" -> gesture(action)
                "screen_tap_element" -> clickElement(
                    targetBounds = action.targetBounds,
                    fallbackX = action.number("x"),
                    fallbackY = action.number("y"),
                )
                "screen_long_press_element" -> longClickElement(
                    targetBounds = action.targetBounds,
                    fallbackX = action.number("x"),
                    fallbackY = action.number("y"),
                    durationMs = action.number("durationMs", 800),
                )
                "screen_scroll" -> scroll(
                    direction = action.text("direction"),
                    amount = action.optionalText("amount") ?: "page",
                    targetBounds = action.targetBounds,
                )
                "screen_input_text" -> inputText(
                    text = action.text("text"),
                    mode = action.optionalText("mode") ?: "replace",
                    submit = action.boolean("submit", false),
                    targetBounds = action.targetBounds,
                )
                "screen_key" -> pressKey(action.text("key"))
                else -> unavailableScreenReply(getString(R.string.screen_read_failed))
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            ScreenReply(
                ToolResult(
                    getString(if (action.writes) R.string.screen_action_unknown else R.string.screen_read_failed),
                    isError = true,
                    effect = if (action.writes) ToolEffect.UNKNOWN else ToolEffect.NONE,
                ),
            )
        }
    }

    internal fun currentForegroundPackage(): String? = runCatching {
        val active = resolveDefaultDisplayRoots().singleOrNull() ?: return@runCatching null
        try {
            val pkg = active.packageName?.toString()
            val window = runCatching { active.window }.getOrNull()
            val overlay = try { isOwnOverlayWindow(window, pkg) } finally { window?.recycle() }
            if (overlay) null else pkg?.takeIf { it.isNotBlank() }
        } finally {
            active.recycle()
        }
    }.getOrNull()

    internal fun isOwnOverlayWindow(window: AccessibilityWindowInfo?, rootPackage: String?): Boolean {
        if (window == null) return false
        if (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return true
        val overlayTitle = runCatching { getString(R.string.floating_progress_title) }.getOrNull()
        val title = window.title?.toString()
        return rootPackage == packageName && !overlayTitle.isNullOrBlank() && title == overlayTitle
    }

    private fun resolveDefaultDisplayRoots(): List<AccessibilityNodeInfo> {
        val activeRoot = rootInActiveWindow
        if (activeRoot != null) {
            val activeWindow = runCatching { activeRoot.window }.getOrNull()
            val isOverlay = try {
                (activeWindow != null && activeWindow.displayId != Display.DEFAULT_DISPLAY &&
                    activeWindow.displayId != Display.INVALID_DISPLAY) ||
                    isOwnOverlayWindow(activeWindow, activeRoot.packageName?.toString())
            } finally {
                activeWindow?.recycle()
            }
            if (!isOverlay) return listOf(activeRoot)
            activeRoot.recycle()
        }
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        if (allWindows.isEmpty()) return emptyList()
        var bestRoot: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE
        try {
            for (window in allWindows) {
                if (window.displayId != Display.DEFAULT_DISPLAY && window.displayId != Display.INVALID_DISPLAY) continue
                if (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                val candidateRoot = runCatching { window.root }.getOrNull() ?: continue
                if (isOwnOverlayWindow(window, candidateRoot.packageName?.toString())) {
                    candidateRoot.recycle()
                    continue
                }
                val score = (if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) 10_000 else 0) +
                    (if (window.isActive) 1_000 else 0) +
                    (if (window.isFocused) 500 else 0) +
                    window.layer
                if (score > bestScore) {
                    bestRoot?.recycle()
                    bestRoot = candidateRoot
                    bestScore = score
                } else {
                    candidateRoot.recycle()
                }
            }
        } finally {
            allWindows.forEach { it.recycle() }
        }
        return listOfNotNull(bestRoot)
    }

    internal suspend fun collectCompactTree(
        maxNodes: Int = SCREEN_NODE_LIMIT,
        observationId: String? = null,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ): CompactTreeResult? = withContext(Dispatchers.IO) {
        require(displayId >= Display.DEFAULT_DISPLAY)
        val selectedWindows = if (displayId == Display.DEFAULT_DISPLAY) emptyList() else {
            val all = windowsOnAllDisplays
            val selected = all.get(displayId).orEmpty().filter {
                it.displayId == displayId && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            }
            for (i in 0 until all.size()) all.valueAt(i).forEach { if (it !in selected) it.recycle() }
            selected
        }
        val roots = if (displayId == Display.DEFAULT_DISPLAY) {
            resolveDefaultDisplayRoots()
        } else {
            selectedWindows.mapNotNull { window ->
                val candidate = window.root ?: return@mapNotNull null
                if (isOwnOverlayWindow(window, candidate.packageName?.toString())) {
                    candidate.recycle()
                    null
                } else {
                    candidate
                }
            }
        }
        if (roots.isEmpty()) { selectedWindows.forEach { it.recycle() }; return@withContext null }
        val nodes = mutableListOf<ScreenNode>()
        val activePath = Collections.newSetFromMap(IdentityHashMap<AccessibilityNodeInfo, Boolean>())
        var visited = 0
        var truncated = false
        val ownPackage = packageName

        fun traverse(
            node: AccessibilityNodeInfo,
            depth: Int,
            rootPackage: String,
            clickableAncestor: ScreenBounds?,
            longClickableAncestor: ScreenBounds?,
            scrollableAncestor: ScreenBounds?,
        ) {
            if (depth > MAX_TREE_DEPTH || visited >= SCREEN_SCAN_LIMIT || !activePath.add(node)) {
                truncated = true
                return
            }
            try {
                visited++
                val pkg = node.packageName?.toString().orEmpty()
                // Skip Theta's own floating overlay only if it appears inside another app's tree;
                // when Theta's own Activity window is active, traverse its full UI hierarchy normally.
                if (rootPackage.isNotEmpty() && rootPackage != ownPackage && pkg == ownPackage && depth > 0) return
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val left = rect.left.coerceAtLeast(0)
                val top = rect.top.coerceAtLeast(0)
                val right = rect.right.coerceAtMost(32767)
                val bottom = rect.bottom.coerceAtMost(32767)
                val bounds = ScreenBounds(left, top, right, bottom)
                val enabled = node.isEnabled
                val clickable = node.isClickable
                val longClickable = node.isLongClickable
                val scrollable = node.isScrollable || hasScrollAction(node)
                val clickTarget = if (clickable && enabled && bounds.valid) bounds else clickableAncestor
                val longClickTarget = if (longClickable && enabled && bounds.valid) bounds else longClickableAncestor
                val scrollTarget = if (scrollable && enabled && bounds.valid) bounds else scrollableAncestor
                val isPassword = node.isPassword
                val showingHint = runCatching { node.isShowingHintText }.getOrDefault(false)
                val rawText = node.text?.toString().orEmpty()
                val realText = when {
                    isPassword -> ""
                    showingHint -> ""
                    else -> shortScreenText(rawText)
                }
                val hintText = when {
                    isPassword -> ""
                    showingHint && rawText.isNotBlank() -> shortScreenText(rawText, 100)
                    else -> shortScreenText(runCatching { node.hintText?.toString().orEmpty() }.getOrDefault(""), 100)
                }
                val desc = if (isPassword) "" else shortScreenText(node.contentDescription?.toString().orEmpty())
                nodes += ScreenNode(
                    packageName = pkg,
                    className = node.className?.toString().orEmpty(),
                    text = realText,
                    description = desc,
                    left = left, top = top, right = right, bottom = bottom,
                    visible = node.isVisibleToUser,
                    clickable = clickable,
                    editable = node.isEditable,
                    scrollable = scrollable,
                    password = isPassword,
                    resourceId = node.viewIdResourceName.orEmpty(),
                    checkable = node.isCheckable,
                    checked = node.isChecked,
                    selected = node.isSelected,
                    longClickable = longClickable,
                    focused = node.isFocused,
                    enabled = enabled,
                    hint = hintText,
                    clickBounds = clickTarget,
                    longClickBounds = longClickTarget,
                    scrollBounds = scrollTarget,
                    windowId = node.windowId,
                )
                for (i in 0 until node.childCount) {
                    if (visited >= SCREEN_SCAN_LIMIT) {
                        truncated = true
                        break
                    }
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    try {
                        traverse(child, depth + 1, rootPackage, clickTarget, longClickTarget, scrollTarget)
                    } finally {
                        child.recycle()
                    }
                }
            } finally {
                activePath.remove(node)
            }
        }

        try {
            roots.forEach { root ->
                traverse(root, 0, root.packageName?.toString().orEmpty(), null, null, null)
            }
            compactScreenTreeWithNodes(nodes, truncated, maxNodes, observationId)
        } finally {
            roots.forEach { it.recycle() }
            selectedWindows.forEach { it.recycle() }
        }
    }

    private suspend fun tree(maxNodes: Int): ScreenReply {
        val result = collectCompactTree(maxNodes)
            ?: return unavailableScreenReply(getString(R.string.screen_read_failed))
        return ScreenReply(ToolResult(structured = result.json, effect = ToolEffect.NONE))
    }

    private suspend fun pressKey(key: String): ScreenReply = withContext(Dispatchers.Main.immediate) {
        if (key == "enter") {
            val root = resolveDefaultDisplayRoots().singleOrNull() ?: return@withContext unavailableScreenReply(getString(R.string.screen_focus_required))
            try {
                val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: return@withContext unavailableScreenReply(getString(R.string.screen_focus_required))
                try { actionReply(focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) }
                finally { focused.recycle() }
            } finally { root.recycle() }
        } else {
            actionReply(performGlobalAction(when (key) {
                "back" -> GLOBAL_ACTION_BACK
                "home" -> GLOBAL_ACTION_HOME
                else -> GLOBAL_ACTION_RECENTS
            }))
        }
    }

    private suspend fun inputText(
        text: String,
        mode: String,
        submit: Boolean,
        targetBounds: ScreenBounds?,
    ): ScreenReply = withContext(Dispatchers.Main.immediate) {
        val root = resolveDefaultDisplayRoots().singleOrNull() ?: return@withContext unavailableScreenReply(getString(R.string.screen_focus_required))
        var target: AccessibilityNodeInfo? = null
        try {
            target = if (targetBounds != null) {
                findNodeMatchingBounds(root, targetBounds) { it.isEditable && it.isEnabled && it.isVisibleToUser }
                    ?: findNodeMatchingBounds(root, targetBounds) { it.isClickable && it.isEnabled }
            } else {
                root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            }
            val node = target ?: return@withContext unavailableScreenReply(getString(R.string.screen_focus_required))
            if (!node.isEditable) {
                // Click container once to activate editor if it wraps an EditText, then re-read focus.
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                val refocused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (refocused == null || !refocused.isEditable) {
                    refocused?.recycle()
                    return@withContext unavailableScreenReply(getString(R.string.screen_focus_required))
                }
                node.recycle()
                target = refocused
            }
            val editable = target!!
            if (!editable.isFocused) {
                editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }
            val finalText: String
            var cursorTarget: Int? = null
            if (mode == "append") {
                if (editable.isPassword) {
                    return@withContext unavailableScreenReply("Cannot safely append to a password field; use mode=replace instead.")
                }
                val showingHint = runCatching { editable.isShowingHintText }.getOrDefault(false)
                val existing = if (showingHint) "" else editable.text?.toString().orEmpty()
                val selStart = editable.textSelectionStart
                val selEnd = editable.textSelectionEnd
                val plan = planAppendText(existing, text, selStart, selEnd)
                finalText = plan.first
                cursorTarget = plan.second
            } else {
                finalText = text
            }
            val applied = editable.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText) },
            )
            if (!applied) return@withContext actionReply(false)
            cursorTarget?.let { pos ->
                editable.performAction(
                    AccessibilityNodeInfo.ACTION_SET_SELECTION,
                    Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, pos)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, pos)
                    },
                )
            }
            var submitted: Boolean? = null
            if (submit) {
                submitted = editable.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            ScreenReply(
                ToolResult(
                    text = getString(R.string.screen_action_sent),
                    structured = kotlinx.serialization.json.buildJsonObject {
                        put("mode", kotlinx.serialization.json.JsonPrimitive(mode))
                        submitted?.let { put("submitted", kotlinx.serialization.json.JsonPrimitive(it)) }
                    },
                    effect = ToolEffect.APPLIED,
                ),
            )
        } finally {
            target?.recycle()
            root.recycle()
        }
    }

    private suspend fun clickElement(
        targetBounds: ScreenBounds?,
        fallbackX: Int,
        fallbackY: Int,
    ): ScreenReply {
        if (targetBounds != null) {
            val clicked = withContext(Dispatchers.Main.immediate) {
                val root = resolveDefaultDisplayRoots().singleOrNull() ?: return@withContext false
                try {
                    val node = findNodeMatchingBounds(root, targetBounds) { it.isClickable && it.isEnabled && it.isVisibleToUser }
                    if (node != null) {
                        try { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                        finally { node.recycle() }
                    } else false
                } finally { root.recycle() }
            }
            if (clicked) return actionReply(true)
        }
        return dispatchTapGesture(fallbackX, fallbackY, 50L)
    }

    private suspend fun longClickElement(
        targetBounds: ScreenBounds?,
        fallbackX: Int,
        fallbackY: Int,
        durationMs: Int,
    ): ScreenReply {
        if (targetBounds != null) {
            val clicked = withContext(Dispatchers.Main.immediate) {
                val root = resolveDefaultDisplayRoots().singleOrNull() ?: return@withContext false
                try {
                    val node = findNodeMatchingBounds(root, targetBounds) { it.isLongClickable && it.isEnabled && it.isVisibleToUser }
                    if (node != null) {
                        try { node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) }
                        finally { node.recycle() }
                    } else false
                } finally { root.recycle() }
            }
            if (clicked) return actionReply(true)
        }
        return dispatchTapGesture(fallbackX, fallbackY, durationMs.toLong())
    }

    private suspend fun scroll(
        direction: String,
        amount: String,
        targetBounds: ScreenBounds?,
    ): ScreenReply {
        val containerBounds: ScreenBounds? = withContext(Dispatchers.Main.immediate) {
            val root = resolveDefaultDisplayRoots().singleOrNull() ?: return@withContext null
            try {
                val candidate = if (targetBounds != null) {
                    findNodeMatchingBounds(root, targetBounds) { (it.isScrollable || hasScrollAction(it)) && it.isEnabled }
                } else {
                    findBestScrollableContainer(root, direction)
                }
                if (candidate != null) {
                    try {
                        val rect = Rect().also(candidate::getBoundsInScreen)
                        val bounds = ScreenBounds(
                            rect.left.coerceAtLeast(0), rect.top.coerceAtLeast(0),
                            rect.right.coerceAtMost(32767), rect.bottom.coerceAtMost(32767),
                        )
                        if (amount == "page") {
                            val actionId = resolveScrollActionId(candidate, direction)
                            if (actionId != null && candidate.performAction(actionId)) {
                                return@withContext ScreenBounds(-1, -1, -1, -1) // Sentinel: native action succeeded
                            }
                        }
                        bounds.takeIf { it.valid }
                    } finally { candidate.recycle() }
                } else null
            } finally { root.recycle() }
        }

        val performedNative = containerBounds?.left == -1
        if (!performedNative) {
            val dm = resources.displayMetrics
            val area = containerBounds ?: ScreenBounds(
                (dm.widthPixels * 0.08f).toInt(),
                (dm.heightPixels * 0.16f).toInt(),
                (dm.widthPixels * 0.92f).toInt(),
                (dm.heightPixels * 0.84f).toInt(),
            )
            val swipe = computeScrollSwipe(area, direction, amount)
            val gestureReply = dispatchSwipeGesture(swipe.x1, swipe.y1, swipe.x2, swipe.y2, if (amount == "small") 160L else 240L)
            if (gestureReply.result.isError) return gestureReply
        }

        // The controller waits once and checks direction against the observations and scroll events.
        return ScreenReply(
            ToolResult(
                text = getString(R.string.screen_action_sent),
                structured = kotlinx.serialization.json.buildJsonObject {
                    put("direction", kotlinx.serialization.json.JsonPrimitive(direction))
                    put("amount", kotlinx.serialization.json.JsonPrimitive(amount))
                    put("method", kotlinx.serialization.json.JsonPrimitive(if (performedNative) "accessibility_action" else "gesture_swipe"))
                },
                effect = ToolEffect.APPLIED,
            ),
        )
    }

    private fun actionReply(ok: Boolean) = ScreenReply(
        ToolResult(
            getString(if (ok) R.string.screen_action_sent else R.string.screen_action_unknown),
            isError = !ok,
            effect = if (ok) ToolEffect.APPLIED else ToolEffect.UNKNOWN,
        ),
    )

    private suspend fun gesture(action: ScreenAction): ScreenReply {
        return if (action.name == "screen_swipe") {
            dispatchSwipeGesture(
                action.number("x1"), action.number("y1"),
                action.number("x2"), action.number("y2"),
                action.number("durationMs", 400).toLong(),
            )
        } else {
            val duration = if (action.name == "screen_tap") 50L else action.number("durationMs", 800).toLong()
            dispatchTapGesture(action.number("x"), action.number("y"), duration)
        }
    }

    private suspend fun dispatchTapGesture(x: Int, y: Int, durationMs: Long): ScreenReply {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return dispatchPathGesture(path, durationMs)
    }

    private suspend fun dispatchSwipeGesture(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ScreenReply {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        return dispatchPathGesture(path, durationMs)
    }

    private suspend fun dispatchPathGesture(path: Path, durationMs: Long): ScreenReply {
        val done = CompletableDeferred<Boolean>()
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1L)))
            .build()
        // Main-thread submission is atomic with respect to cancellation; once accepted we must
        // await onCompleted/onCancelled even if the invocation is already logically cancelled.
        return withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            val callerJob = currentCoroutineContext()[kotlinx.coroutines.Job]
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { done.complete(true) }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    done.complete(false)
                    if (callerJob?.isActive == true) {
                        ScreenRuntime.onGestureCancelledByUser?.invoke()
                    }
                }
            }, null)
            if (!accepted) return@withContext unavailableScreenReply(getString(R.string.screen_action_unavailable))
            try { actionReply(done.await()) }
            finally { withContext(NonCancellable) { done.await() } }
        }
    }

    private suspend fun capture(annotateNodes: List<IndexedScreenNode>): ScreenReply {
        return captureBitmap { bitmap ->
            encodeScreenCapture(bitmap, bitmap.width, bitmap.height, annotateNodes)
        }
    }

    private suspend fun zoom(x1: Int, y1: Int, x2: Int, y2: Int): ScreenReply {
        return captureBitmap { bitmap ->
            cropAndEncodeScreenRegion(bitmap, x1, y1, x2, y2, bitmap.width, bitmap.height)
        }
    }

    private suspend fun captureBitmap(transform: (Bitmap) -> ToolResult): ScreenReply {
        val done = CompletableDeferred<Result<Bitmap>>()
        return withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            takeScreenshot(Display.DEFAULT_DISPLAY, Executor { it.run() }, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    val result = runCatching {
                        val hardware = requireNotNull(Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace))
                        try { requireNotNull(hardware.copy(Bitmap.Config.ARGB_8888, false)) } finally { hardware.recycle() }
                    }
                    buffer.close(); done.complete(result)
                }
                override fun onFailure(errorCode: Int) { done.complete(Result.failure(IllegalStateException("Capture unavailable"))) }
            })
            var bitmap: Bitmap? = null
            try {
                bitmap = done.await().getOrThrow()
                ScreenReply(withContext(Dispatchers.Default) { transform(bitmap) })
            } finally {
                // Drain late callbacks and release their buffer before the worker releases screen.
                withContext(NonCancellable) { (bitmap ?: done.await().getOrNull())?.recycle() }
            }
        }
    }

    private fun findNodeMatchingBounds(
        root: AccessibilityNodeInfo,
        target: ScreenBounds,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val queue = java.util.ArrayDeque<AccessibilityNodeInfo>()
        queue.add(AccessibilityNodeInfo.obtain(root))
        var visited = 0
        var best: AccessibilityNodeInfo? = null
        try {
            while (queue.isNotEmpty() && visited < SCREEN_SCAN_LIMIT) {
                val node = queue.removeFirst()
                visited++
                val rect = Rect().also(node::getBoundsInScreen)
                val matchesBounds = rect.left == target.left && rect.top == target.top &&
                    rect.right == target.right && rect.bottom == target.bottom
                if (matchesBounds && predicate(node)) {
                    best = node
                    break
                }
                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i) }.getOrNull()?.let(queue::addLast)
                }
                node.recycle()
            }
        } finally {
            queue.forEach { it.recycle() }
        }
        return best
    }

    private fun findBestScrollableContainer(root: AccessibilityNodeInfo, direction: String): AccessibilityNodeInfo? {
        val queue = java.util.ArrayDeque<AccessibilityNodeInfo>()
        queue.add(AccessibilityNodeInfo.obtain(root))
        var visited = 0
        var best: AccessibilityNodeInfo? = null
        var bestScore = -1L
        try {
            while (queue.isNotEmpty() && visited < 512) {
                val node = queue.removeFirst()
                visited++
                var kept = false
                if (node.isVisibleToUser && node.isEnabled && (node.isScrollable || hasScrollAction(node))) {
                    val rect = Rect().also(node::getBoundsInScreen)
                    val area = rect.width().toLong().coerceAtLeast(0L) * rect.height().toLong().coerceAtLeast(0L)
                    if (area > 0) {
                        val actionBonus = if (resolveScrollActionId(node, direction) != null) 10_000_000_000L else 0L
                        val score = actionBonus + area
                        if (score > bestScore) {
                            best?.recycle()
                            best = node
                            bestScore = score
                            kept = true
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i) }.getOrNull()?.let(queue::addLast)
                }
                if (!kept) node.recycle()
            }
        } finally {
            queue.forEach { it.recycle() }
        }
        return best
    }

    private fun hasScrollAction(node: AccessibilityNodeInfo): Boolean {
        val ids = node.actionList?.map { it.id } ?: return false
        return ids.any { it in SCROLL_ACTION_IDS }
    }

    private fun resolveScrollActionId(node: AccessibilityNodeInfo, direction: String): Int? {
        val ids = node.actionList?.map { it.id }?.toSet() ?: return null
        val exact = when (direction) {
            "down" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
            "up" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
            "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
            "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
            else -> return null
        }
        if (exact in ids) return exact
        val page = when (direction) {
            "down" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN.id
            "up" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP.id
            "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_LEFT.id
            "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT.id
            else -> null
        }
        if (page != null && page in ids) return page
        return when (direction) {
            "down", "right" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD.takeIf { it in ids }
            "up", "left" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD.takeIf { it in ids }
            else -> null
        }
    }

    private val SCROLL_ACTION_IDS = setOf(
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id,
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_LEFT.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT.id,
    )
}

internal data class ScrollSwipeVector(val x1: Int, val y1: Int, val x2: Int, val y2: Int)

/**
 * Translates a content-browsing direction ("down" = reveal content below) into a finger swipe vector.
 */
internal fun computeScrollSwipe(area: ScreenBounds, direction: String, amount: String): ScrollSwipeVector {
    val span = if (amount == "small") 0.35f else 0.68f
    val margin = (1f - span) / 2f
    val cx = area.centerX
    val cy = area.centerY
    return when (direction) {
        "down" -> ScrollSwipeVector(
            x1 = cx, y1 = area.top + (area.height * (1f - margin)).toInt(),
            x2 = cx, y2 = area.top + (area.height * margin).toInt(),
        )
        "up" -> ScrollSwipeVector(
            x1 = cx, y1 = area.top + (area.height * margin).toInt(),
            x2 = cx, y2 = area.top + (area.height * (1f - margin)).toInt(),
        )
        "right" -> ScrollSwipeVector(
            x1 = area.left + (area.width * (1f - margin)).toInt(), y1 = cy,
            x2 = area.left + (area.width * margin).toInt(), y2 = cy,
        )
        "left" -> ScrollSwipeVector(
            x1 = area.left + (area.width * margin).toInt(), y1 = cy,
            x2 = area.left + (area.width * (1f - margin)).toInt(), y2 = cy,
        )
        else -> throw IllegalArgumentException("Unsupported scroll direction: $direction")
    }
}

/**
 * Reconstructs appended text using UTF-16 selection bounds, returning (newText, newCursorOffset).
 */
internal fun planAppendText(
    existing: String,
    inserted: String,
    selectionStart: Int,
    selectionEnd: Int,
): Pair<String, Int> {
    val validSel = selectionStart in 0..existing.length && selectionEnd in 0..existing.length
    val start = if (validSel) minOf(selectionStart, selectionEnd) else existing.length
    val end = if (validSel) maxOf(selectionStart, selectionEnd) else existing.length
    val combined = existing.substring(0, start) + inserted + existing.substring(end)
    return combined to (start + inserted.length)
}
