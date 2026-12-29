package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ScreenControllerTest {
    private class Backend(override var ready: Boolean = true,
        var reply: ScreenReply = ScreenReply(ToolResult("ok", effect = ToolEffect.APPLIED))) : ScreenControlBackend {
        val actions = mutableListOf<ScreenAction>()
        override suspend fun execute(action: ScreenAction): ScreenReply { actions += action; return reply }
    }
    private val env = ToolEnv("run", "session", "call", true, { _, _ -> })

    private fun treeReply() = ScreenReply(ToolResult(structured = buildJsonObject {
        putJsonArray("nodes") { add(buildJsonObject { put("resourceId", "toggle") }) }
    }, effect = ToolEffect.NONE))

    @Test fun treePrefersReadyAccessibilityWithoutStartingRoot() = runBlocking {
        val root = Backend(); val access = Backend(reply = treeReply())
        val control = ScreenController(root, access, { "missing" })
        assertEquals(access.reply.result, control.execute(ScreenAction("screen_ui_tree", buildJsonObject {})))
        assertEquals(1, access.actions.size); assertTrue(root.actions.isEmpty())
    }

    @Test fun emptyUnavailableOrFailedTreeFallsBackToRootOnce() = runBlocking {
        val tree = ScreenAction("screen_ui_tree", buildJsonObject {})
        val root = Backend(reply = treeReply()); val access = Backend()
        val control = ScreenController(root, access, { "missing" })
        for (reply in listOf(
            ScreenReply(ToolResult(structured = buildJsonObject { putJsonArray("nodes") {} }, effect = ToolEffect.NONE)),
            unavailableScreenReply("no active window"),
            ScreenReply(ToolResult("read failed", isError = true, effect = ToolEffect.NONE)),
        )) {
            access.reply = reply
            assertEquals(root.reply.result, control.execute(tree))
        }
        assertEquals(3, access.actions.size); assertEquals(3, root.actions.size)
        access.ready = false
        assertEquals(root.reply.result, control.execute(tree))
        assertEquals(3, access.actions.size); assertEquals(4, root.actions.size)
        root.ready = false; access.ready = true; access.reply = treeReply()
        assertEquals(access.reply.result, control.execute(tree))
        access.reply = unavailableScreenReply("no window")
        assertEquals(access.reply.result, control.execute(tree))
        access.ready = false
        assertTrue(control.execute(tree).isError)
    }

    @Test fun treeExceptionFallsBackButCancellationDoesNot() = runBlocking {
        var failure: Exception = IllegalStateException("read failed")
        val access = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply = throw failure
        }
        val root = Backend(reply = treeReply())
        val control = ScreenController(root, access, { "missing" })
        val action = ScreenAction("screen_ui_tree", buildJsonObject {})
        assertEquals(root.reply.result, control.execute(action))
        failure = CancellationException("cancelled read")
        try { control.execute(action); fail("Cancellation was swallowed") }
        catch (cancelled: CancellationException) { assertSame(failure, cancelled) }
        assertEquals(1, root.actions.size)
    }

    @Test fun treeFallbackWaitsForAccessibilityWorkerCleanup() = runBlocking {
        val entered = CompletableDeferred<Unit>(); val cleanup = CompletableDeferred<Unit>()
        val access = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply {
                entered.complete(Unit)
                try { return unavailableScreenReply("failed read") }
                finally { withContext(NonCancellable) { cleanup.await() } }
            }
        }
        val root = Backend(reply = treeReply())
        val result = async { ScreenController(root, access, { "missing" }).execute(ScreenAction("screen_ui_tree", buildJsonObject {})) }
        entered.await(); yield(); assertTrue(root.actions.isEmpty()); assertFalse(result.isCompleted)
        cleanup.complete(Unit); assertEquals(root.reply.result, result.await()); assertEquals(1, root.actions.size)
    }

    @Test fun captureAndZoomPreferReadyAccessibilityAndFallBackToRoot() = runBlocking {
        for (action in listOf(
            ScreenAction("screen_capture", buildJsonObject {}),
            ScreenAction("screen_zoom", buildJsonObject { put("x1", 0); put("y1", 0); put("x2", 500); put("y2", 500) }),
        )) {
            val root = Backend(reply = ScreenReply(ToolResult("root", effect = ToolEffect.NONE)))
            val access = Backend(reply = ScreenReply(ToolResult("access", effect = ToolEffect.NONE)))
            val control = ScreenController(root, access, { "missing" })
            assertEquals("access", control.execute(action).text)
            assertEquals(1, access.actions.size); assertTrue(root.actions.isEmpty())

            // Error or unavailable on Accessibility falls back to Root.
            access.reply = ScreenReply(ToolResult("rate limited", isError = true, effect = ToolEffect.NONE))
            assertEquals("root", control.execute(action).text)
            assertEquals(2, access.actions.size); assertEquals(1, root.actions.size)

            access.ready = false
            assertEquals("root", control.execute(action).text)
            assertEquals(2, access.actions.size); assertEquals(2, root.actions.size)
        }
    }

    @Test fun writeActionsStillPreferRoot() = runBlocking {
        val rootPreferred = listOf(
            "screen_tap",
            "screen_long_press",
            "screen_swipe",
            "screen_scroll",
            "screen_key",
            "app_launch",
            "screen_input_text",
        )
        for (name in rootPreferred) {
            val root = Backend(); val access = Backend()
            val control = ScreenController(root, access, { "missing" })
            val args = when (name) {
                "screen_tap", "screen_long_press" -> buildJsonObject { put("x", 10); put("y", 20) }
                "screen_swipe" -> buildJsonObject { put("x1", 10); put("y1", 20); put("x2", 30); put("y2", 40) }
                "screen_scroll" -> buildJsonObject { put("direction", "down") }
                else -> buildJsonObject {}
            }
            val action = ScreenAction(name, args)
            assertEquals(root.reply.result, control.execute(action))
            assertTrue(access.actions.isEmpty())
            root.reply = unavailableScreenReply("unavailable")
            assertEquals(access.reply.result, control.execute(action))
            assertEquals(1, access.actions.size)
        }
    }

    @Test fun prefersGrantedRootAndFallsBackOnlyBeforeAnActionStarts() = runBlocking {
        val root = Backend(); val access = Backend()
        val control = ScreenController(root, access, { "Enable Theta in Accessibility settings" })
        val action = ScreenAction("screen_tap", Json.parseToJsonElement("""{"x":1,"y":2}""").jsonObject)
        control.execute(action); assertEquals(1, root.actions.size); assertTrue(access.actions.isEmpty())
        root.ready = false; control.execute(action); assertEquals(1, access.actions.size)
        root.ready = true; root.reply = unavailableScreenReply("no grant")
        control.execute(action); assertEquals(2, access.actions.size)
        root.reply = ScreenReply(ToolResult("unknown", isError = true, effect = ToolEffect.UNKNOWN))
        assertEquals(ToolEffect.UNKNOWN, control.execute(action).effect); assertEquals(2, access.actions.size)
        root.ready = false; access.ready = false
        val denied = control.execute(action)
        assertTrue(denied.isError); assertEquals(ToolEffect.NONE, denied.effect); assertTrue(denied.text.contains("Accessibility"))
    }

    @Test fun unicodeIsPreservedAndInvalidInputNeverReachesBackend() = runBlocking {
        val backend = Backend(); val control = ScreenController(backend, backend, { "missing" })
        val tool = ScreenTool("screen_input_text", control)
        val text = "中文 😀 e\u0301\n'\";$(do-not-execute)\\"
        tool.call(buildJsonObject { put("text", text) }, env)
        assertEquals(text, backend.actions.single().text("text"))
        for (invalid in listOf("\u0000", "\uD800", "\uDC00", "x".repeat(16_385))) {
            try { tool.call(buildJsonObject { put("text", invalid) }, env); fail("Accepted malformed input") }
            catch (_: IllegalArgumentException) { }
        }
        assertEquals(1, backend.actions.size)
        val tap = ScreenTool("screen_tap", control)
        for (json in listOf("""{"x":-1,"y":2}""", """{"x":1.5,"y":2}""", """{"x":"1","y":2}""", """{"x":1,"y":2,"extra":3}""")) {
            try { tap.call(Json.parseToJsonElement(json).jsonObject, env); fail("Invalid coordinate accepted") }
            catch (_: IllegalArgumentException) { } catch (_: IllegalStateException) { }
        }
        assertEquals(1, backend.actions.size)
    }

    @Test fun everyToolUsesScreenLeaseAndReadWriteRisksRemainExplicit() {
        val b = Backend(); val c = ScreenController(b, b, { "missing" })
        assertEquals(17, ScreenTool.descriptions.size)
        ScreenTool.descriptions.keys.forEach {
            val tool = ScreenTool(it, c)
            assertEquals("screen", tool.spec.exclusiveResource)
            assertFalse(tool.spec.idempotent)
            assertEquals(if (it in ScreenTool.reads) ToolRisk.READ else ToolRisk.DEVICE_CONTROL, tool.spec.risk)
        }
    }

    @Test fun cancellationJoinsBackendAndRestoresCaptureVisibility() = runBlocking {
        for (action in listOf("screen_capture", "screen_tap", "screen_long_press", "screen_swipe")) {
            val entered = CompletableDeferred<Unit>(); val exit = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()
            val backend = object : ScreenControlBackend {
                override val ready = true
                override suspend fun execute(action: ScreenAction): ScreenReply {
                    entered.complete(Unit)
                    try { awaitCancellation() } finally { withContext(NonCancellable) { exit.await(); events += "exited" } }
                }
            }
            val hook = object : ScreenCaptureVisibilityHook {
                override suspend fun beforeCapture() { events += "hidden" }
                override suspend fun afterCapture() { events += "visible" }
            }
            val job = launch { ScreenController(backend, backend, { "missing" }, hook).execute(ScreenAction(action, buildJsonObject { })) }
            entered.await(); job.cancel(); yield()
            assertFalse(job.isCompleted); assertEquals(listOf("hidden"), events)
            exit.complete(Unit); job.join(); assertEquals(listOf("hidden", "exited", "visible"), events)
        }
    }

    @Test fun visibilityRestoredWhenCaptureFailsBeforeStarting() = runBlocking {
        val backend = Backend(ready = false); var restored = false
        val hook = object : ScreenCaptureVisibilityHook {
            override suspend fun beforeCapture() { error("hide failure") }
            override suspend fun afterCapture() { restored = true }
        }
        try { ScreenController(backend, backend, { "missing" }, hook).execute(ScreenAction("screen_capture", buildJsonObject {})); fail() }
        catch (_: IllegalStateException) { }
        assertTrue(restored); assertTrue(backend.actions.isEmpty())
    }

    @Test fun imageDimensionsRespectBoundsWithoutUpscalingOrOverflow() {
        assertEquals(800 to 1200, screenImageSize(2400, 3600))
        assertEquals(1200 to 600, screenImageSize(4000, 2000))
        assertEquals(1 to 1200, screenImageSize(1, 16000))
        assertEquals(960 to 1440, screenImageSize(2400, 3600, SCREEN_ZOOM_EDGE))
        assertEquals(320 to 240, screenImageSize(320, 240))
        for (size in listOf(0 to 100, 100 to -1, Int.MAX_VALUE to Int.MAX_VALUE, 16000 to 16000)) {
            assertThrows(IllegalArgumentException::class.java) { screenImageSize(size.first, size.second) }
        }
    }
}
