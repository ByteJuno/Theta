package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.graphics.BitmapFactory
import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.util.Base64

/** A separate controller retains observation identities for this display, never for Display 0. */
internal class VirtualDisplayRoute(
    private val preferred: () -> Boolean,
    private val session: VirtualDisplaySession,
    private val collect: suspend (Int, Int) -> CompactTreeResult?,
    private val component: (String) -> String?,
    private val confirmRoot: suspend (ToolEnv) -> Boolean = { false },
    private val mainForegroundPackage: () -> String? = { null },
    private val ownPackage: String = "io.github.bytejuno.thetacore",
    private val confirmMainSwitch: suspend (ToolEnv) -> Boolean = { true },
    private val runCanvasOverrides: java.util.concurrent.ConcurrentHashMap<String, RequestedDisplay> = java.util.concurrent.ConcurrentHashMap(),
    private val routed: (String, RequestedDisplay) -> Boolean = { _, _ -> true },
    private val approvedMainRuns: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap()),
) : ScreenRoute {
    private var lastGeneration: Long? = null
    private val backend = object : ScreenControlBackend {
        override val ready get() = session.state.value.displayId != null
        override suspend fun execute(action: ScreenAction): ScreenReply {
            val id = requireNotNull(session.state.value.displayId)
            if (action.name == "screen_ui_tree") {
                val tree = collect(id, action.number("maxNodes", SCREEN_NODE_LIMIT))
                    ?: return ScreenReply(failure("SECONDARY_TREE_UNAVAILABLE"))
                return ScreenReply(ToolResult(structured = tree.json, effect = ToolEffect.NONE))
            }
            if (action.name in setOf("screen_capture", "screen_zoom")) {
                val reply = session.exchange(VirtualDisplayCommand("capture"))
                val frame = CaptureFrame(Base64.getDecoder().decode(reply.getValue("jpeg").jsonPrimitive.content),
                    reply.getValue("width").jsonPrimitive.int, reply.getValue("height").jsonPrimitive.int,
                    reply.getValue("protectedDisplay").jsonPrimitive.boolean)
                require(frame.width == session.size.width && frame.height == session.size.height)
                session.publish(frame)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size, bounds)
                require(bounds.outWidth in 1..SCREEN_IMAGE_EDGE && bounds.outHeight in 1..SCREEN_IMAGE_EDGE)
                // Fast path: daemon already encoded a bounded JPEG with FLAG_SECURE detection;
                // skip decoding and re-encoding when no zoom crop or SoM annotation is needed.
                if (action.name == "screen_capture" && action.annotateNodes.isEmpty()) {
                    val protected = frame.isLikelyProtectedBlackFrame
                    return ScreenReply(
                        ToolResult(
                            text = if (protected) FLAG_SECURE_BLACK_NOTICE else "",
                            structured = buildJsonObject {
                                put("width", bounds.outWidth); put("height", bounds.outHeight)
                                put("originalWidth", frame.width); put("originalHeight", frame.height)
                                put("coordinateSpace", "original display pixels")
                                put("normalizedRange", "0..$NORMALIZED_COORD_MAX")
                                put("displayId", id)
                                if (protected) put("protectedBlackScreen", true)
                                put("protectedDisplay", protected)
                            },
                            effect = ToolEffect.NONE,
                        ).withContent(listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", frame.jpeg))),
                    )
                }
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size))
                val image = try {
                    if (action.name == "screen_zoom") cropAndEncodeScreenRegion(bitmap,
                        action.number("x1"), action.number("y1"), action.number("x2"), action.number("y2"), frame.width, frame.height)
                    else encodeScreenCapture(bitmap, frame.width, frame.height, action.annotateNodes)
                } finally { bitmap.recycle() }
                val protected = frame.isLikelyProtectedBlackFrame || (image.structured as? JsonObject)?.get("protectedBlackScreen")?.jsonPrimitive?.booleanOrNull == true
                return ScreenReply(image.copy(text = if (protected) FLAG_SECURE_BLACK_NOTICE else image.text,
                    structured = buildJsonObject {
                        (image.structured as JsonObject).forEach { (k, v) -> put(k, v) }
                        put("originalWidth", frame.width); put("originalHeight", frame.height)
                        put("displayId", id); put("protectedDisplay", protected)
                    }))
            }
            val op = when (action.name) {
                "screen_tap", "screen_tap_element" -> "tap"
                "screen_long_press", "screen_long_press_element" -> "long_press"
                "screen_swipe", "screen_scroll" -> "swipe"
                "screen_key" -> "key"
                "screen_input_text" -> "input_text"
                "app_launch" -> "launch_app"
                else -> return ScreenReply(failure("UNSUPPORTED_VIRTUAL_ACTION"))
            }
            val args = buildJsonObject {
                when (op) {
                    "tap", "long_press" -> {
                        put("x", action.number("x")); put("y", action.number("y"))
                        if (op == "long_press") put("durationMs", action.number("durationMs", 800))
                    }
                    "swipe" -> {
                        if (action.name == "screen_scroll") {
                            val area = action.targetBounds ?: ScreenBounds(session.size.width / 10, session.size.height / 6,
                                session.size.width * 9 / 10, session.size.height * 5 / 6)
                            val vector = computeScrollSwipe(area, action.text("direction"), action.optionalText("amount") ?: "page")
                            put("x1", vector.x1); put("y1", vector.y1); put("x2", vector.x2); put("y2", vector.y2)
                            put("durationMs", if (action.optionalText("amount") == "small") 160 else 240)
                        } else {
                            listOf("x1", "y1", "x2", "y2").forEach { put(it, action.number(it)) }; put("durationMs", action.number("durationMs", 400))
                        }
                    }
                    "key" -> put("keyCode", mapOf("back" to 4, "home" to 3, "recents" to 187, "enter" to 66).getValue(action.text("key")))
                    "input_text" -> {
                        put("text", action.text("text")); put("mode", action.optionalText("mode") ?: "replace"); put("submit", action.boolean("submit"))
                    }
                    "launch_app" -> put("component", component(action.text("packageName")) ?: throw VirtualDisplayFailure("APP_NOT_LAUNCHABLE", connectionUsable = true))
                }
            }
            val command = VirtualDisplayCommand(op, args)
            try { VirtualDisplayProtocol.encode(command, session.size) }
            catch (_: Exception) { throw VirtualDisplayFailure("INVALID_COMMAND", connectionUsable = true) }
            // Empty append without submit is a true no-op, including targeted input: do not
            // change focus, selection or the clipboard merely to append zero characters.
            if (op == "input_text" && args.getValue("text").jsonPrimitive.content.isEmpty() &&
                args.getValue("mode").jsonPrimitive.content == "append" && !args.getValue("submit").jsonPrimitive.boolean) {
                return ScreenReply(ToolResult(structured = buildJsonObject { put("displayId", id) }, effect = ToolEffect.NONE))
            }
            if (op == "input_text" && action.targetBounds != null) {
                session.exchange(VirtualDisplayCommand("tap", buildJsonObject {
                    put("x", action.targetBounds.centerX); put("y", action.targetBounds.centerY)
                }))
                // A tap can move focus to a different editor or even a different app.
                kotlinx.coroutines.delay(120)
                val expected = action.targetEditor
                val fresh = collect(id, SCREEN_NODE_LIMIT)
                val focused = fresh?.kept?.singleOrNull { it.node.editable && it.node.focused }?.node
                if (expected == null || focused == null || !focused.enabled || focused.password ||
                    fresh.packageName != expected.packageName || !expected.sameTarget(focused) ||
                    expected.bounds != focused.bounds) {
                    throw VirtualDisplayFailure("EDITOR_FOCUS_CHANGED", priorWriteApplied = true, connectionUsable = true)
                }
            }
            if (op == "tap" || op == "long_press") {
                val w = session.size.width.coerceAtLeast(1).toFloat()
                val h = session.size.height.coerceAtLeast(1).toFloat()
                session.publishTouch(
                    args.getValue("x").jsonPrimitive.int / w,
                    args.getValue("y").jsonPrimitive.int / h,
                    isSwipe = false,
                )
            } else if (op == "swipe") {
                val w = session.size.width.coerceAtLeast(1).toFloat()
                val h = session.size.height.coerceAtLeast(1).toFloat()
                session.publishTouch(
                    args.getValue("x1").jsonPrimitive.int / w,
                    args.getValue("y1").jsonPrimitive.int / h,
                    args.getValue("x2").jsonPrimitive.int / w,
                    args.getValue("y2").jsonPrimitive.int / h,
                    isSwipe = true,
                )
            }
            session.exchange(command)
            if (op == "launch_app") session.launched(action.text("packageName"))
            return ScreenReply(ToolResult(structured = buildJsonObject { put("displayId", id) }, effect = ToolEffect.APPLIED))
        }
    }
    private val controller = ScreenController(backend, backend, {
        val state = session.state.value
        if (state.displayId != null && state.activePackageName == null) {
            "Background display is ready, but no app has been launched on it yet. Call app_launch first to open the target app on the background display, then observe or capture it."
        } else {
            "Virtual display unavailable"
        }
    },
        displaySizeProvider = { session.size.width to session.size.height },
        afterActionPolicy = DefaultScreenAfterActionPolicy,
        activityProvider = {
            session.state.value.displayId?.let {
                io.github.bytejuno.thetacore.screen.ThetaAccessibilityService.connected?.activityFor(it)
            }
        },
        treeCollector = { n -> session.state.value.displayId?.let { collect(it, n) } })

    override suspend fun execute(action: ScreenAction, env: ToolEnv?): ToolResult? {
        val requested = RequestedDisplay.parse(action.optionalText("display"))
            ?: return ToolResult(
                text = "Invalid display target; use auto, virtual, or main.",
                structured = buildJsonObject { put("code", "INVALID_DISPLAY"); put("route", "virtualDisplay") },
                isError = true,
                effect = ToolEffect.NONE,
            )
        val runKey = env?.runId
        val sticky = runKey?.let { runCanvasOverrides[it] }
        val firstBatchStep = if (action.name == "screen_actions") {
            (action.args["steps"] as? JsonArray)?.firstOrNull() as? JsonObject
        } else null
        val targetPkg = when {
            action.name == "app_launch" -> action.optionalText("packageName")
            firstBatchStep?.get("action")?.jsonPrimitive?.contentOrNull == "app_launch" ->
                firstBatchStep["packageName"]?.jsonPrimitive?.contentOrNull
            else -> null
        }
        val decision = decideCanvasRoute(preferred(), requested, sticky, targetPkg, mainForegroundPackage(), ownPackage)
        if (!decision.useVirtual) {
            if (preferred() && requested == RequestedDisplay.MAIN && env != null && !env.unattended && runKey != null) {
                if (runKey !in approvedMainRuns) {
                    if (!confirmMainSwitch(env)) {
                        return ToolResult(
                            text = "Main-screen switch was not approved. Stay on the background virtual display or ask the user to take over manually.",
                            structured = buildJsonObject { put("code", "MAIN_SWITCH_DENIED"); put("route", "virtualDisplay") },
                            isError = true,
                            effect = ToolEffect.NONE,
                        )
                    }
                    approvedMainRuns += runKey
                }
            }
            // Check again after consent, before changing the sticky target or showing an indicator.
            if (runKey != null && !routed(runKey, RequestedDisplay.MAIN)) return screenHandoffResult()
            if (runKey != null && (requested == RequestedDisplay.MAIN || decision.reason in setOf("already_on_main", "main_only_package"))) {
                runCanvasOverrides[runKey] = RequestedDisplay.MAIN
            }
            return null
        }
        if (runKey != null && (requested == RequestedDisplay.VIRTUAL || action.name == "app_launch" || targetPkg != null)) {
            runCanvasOverrides[runKey] = RequestedDisplay.VIRTUAL
        }
        if (!session.ready && env != null) confirmRoot(env)
        // A clear error is safer than moving a background-intended action onto the user's screen.
        return try {
            session.use(env?.runId ?: "direct") { id ->
                if (runKey != null && !routed(runKey, RequestedDisplay.VIRTUAL)) return@use screenHandoffResult()
                if (lastGeneration != session.state.value.generation) {
                    controller.clearSnapshot(); lastGeneration = session.state.value.generation
                }
                try {
                    controller.execute(action, env).also {
                        // A successful launch may advance the preview generation inside execute.
                        // Its after-action snapshot already belongs to the new package.
                        lastGeneration = session.state.value.generation
                    }
                } catch (error: Throwable) {
                    // A failed command can leave this display alive after changing its UI.
                    // Invalidate under the session gate, before another operation observes it.
                    controller.clearSnapshot()
                    throw error
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: VirtualDisplayFailure) { failure(error.code, action.writes && error.mayHaveExecuted, error.priorWriteApplied) }
        catch (_: Exception) { failure("VIRTUAL_DISPLAY_FAILED", action.writes) }
    }
    private fun failure(code: String, unknown: Boolean = false, priorWriteApplied: Boolean = false) = ToolResult(
        text = if (unknown) "Background screen action may have executed. Do not replay it; inspect the display or ask for manual takeover."
            else if (priorWriteApplied) "Background screen action stopped after an earlier step was applied ($code). Inspect the display before continuing; do not replay the whole action."
            else if (code == "RESTRICTED_BY_OS") "This OS restricts shell virtual displays. Use Root or retry with display=\"main\" to request main-screen control."
            else if (code == "FRAME_UNAVAILABLE" && session.state.value.activePackageName == null)
                "Background display is ready, but no app has been launched on it yet so there is no frame to capture. Call app_launch first to open the target app on the background display, then capture or observe it."
            else "Background display is unavailable ($code). Retry with display=\"main\" to request main-screen control, or check device permissions.",
        structured = buildJsonObject { put("code", code); put("route", "virtualDisplay"); put("priorWriteApplied", priorWriteApplied) }, isError = true,
        effect = if (unknown) ToolEffect.UNKNOWN else if (priorWriteApplied) ToolEffect.APPLIED else ToolEffect.NONE)
}
