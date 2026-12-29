package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.automation.TaskToolGroup
import io.github.bytejuno.thetacore.automation.TaskToolScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ScreenBatchRegressionTest {
    private val env = ToolEnv("run", "session", "call", true, { _, _ -> })
    private var nodes = listOf(row(0))
    private val sent = mutableListOf<String>()
    private var onSend: (ScreenAction) -> ToolResult = { ToolResult("ok", effect = ToolEffect.APPLIED) }
    private val backend = object : ScreenControlBackend {
        override val ready = true
        override suspend fun execute(action: ScreenAction): ScreenReply {
            sent.add(action.name)
            return ScreenReply(onSend(action))
        }
    }
    private val control = ScreenController(
        backend, backend, { "offline" },
        displaySizeProvider = { 1080 to 2400 },
        afterActionPolicy = object : ScreenAfterActionPolicy {
            override fun settleDelayMs(actionName: String) = 0L
        },
        treeCollector = { compactScreenTreeWithNodes(nodes, maxNodes = it) },
    )

    private fun row(i: Int) = ScreenNode(
        packageName = "com.example.shop", className = "Button", text = "row$i", description = "",
        left = 20, top = 30 * i, right = 500, bottom = 30 * i + 29,
        visible = true, clickable = true, editable = false, scrollable = false,
    )
    private suspend fun batch(vararg steps: JsonObject) =
        ScreenTool("screen_actions", control).call(buildJsonObject { put("steps", JsonArray(steps.toList())) }, env)

    private val launch = buildJsonObject { put("action", "app_launch"); put("packageName", "com.example.shop") }
    private val wait = buildJsonObject { put("action", "screen_wait"); put("waitForText", "never appears"); put("timeoutMs", 500) }
    private val enter = buildJsonObject { put("action", "screen_key"); put("key", "enter") }

    @Test fun stopOnUnmatchedWaitBeforeSendingEnter() = runBlocking {
        val result = batch(launch, wait, enter)
        assertEquals("commands sent", listOf("app_launch"), sent)
        assertTrue(result.isError)
        assertEquals(ToolEffect.APPLIED, result.effect)
        assertEquals(1, result.structured!!.jsonObject.getValue("completedSteps").jsonPrimitive.int)
        assertEquals(1, result.structured!!.jsonObject.getValue("failedStep").jsonPrimitive.int)
    }

    @Test fun timeoutInFinalWaitDoesNotCountAsCompleted() = runBlocking {
        val result = batch(wait)
        assertTrue("unexpected success: " + result.structured, result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
        assertEquals(0, result.structured!!.jsonObject.getValue("completedSteps").jsonPrimitive.int)
        assertFalse(result.structured!!.jsonObject.getValue("matched").jsonPrimitive.boolean)
    }

    @Test fun retainsActualLaunchTargetForAfterAction() = runBlocking {
        val result = batch(launch)
        assertEquals("confirmed", result.structured!!.jsonObject.getValue("launchStatus").jsonPrimitive.content)
    }

    @Test fun reportsRequestedSmallScrollDirection() = runBlocking {
        val result = batch(buildJsonObject { put("action", "screen_scroll"); put("direction", "down"); put("amount", "small") })
        assertEquals("small", result.structured!!.jsonObject.getValue("amount").jsonPrimitive.content)
        assertEquals("down", result.structured!!.jsonObject.getValue("direction").jsonPrimitive.content)
    }

    @Test fun unchangedLongListIsNotScrollEvidence() = runBlocking {
        nodes = List(70, ::row)
        ScreenTool("screen_observe", control).call(buildJsonObject {}, env)
        assertEquals(70, control.currentSnapshot()!!.nodes.size)
        val result = ScreenTool("screen_scroll", control).call(buildJsonObject { put("direction", "down") }, env)
        val body = result.structured!!.jsonObject
        assertEquals(40, body.getValue("after").jsonObject.getValue("nodes").jsonArray.size)
        assertNotEquals("same 70 items truncated to 40", true, body["moved"]?.jsonPrimitive?.boolean)
        assertNotEquals(true, body.getValue("after").jsonObject["screenChanged"]?.jsonPrimitive?.boolean)
    }

    @Test fun replacedButtonAtSamePositionMustNotBeTapped() = runBlocking {
        val snapshot = ScreenTool("screen_observe", control).call(buildJsonObject {}, env)
        val id = snapshot.structured!!.jsonObject.getValue("observationId")
        nodes = listOf(row(0).copy(text = "different action"))
        val result = ScreenTool("screen_tap_element", control).call(buildJsonObject {
            put("index", 0)
            put("observationId", id)
        }, env)
        assertTrue("unexpected tap: " + sent, sent.isEmpty())
        assertTrue(result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
    }

    @Test fun onlyAUniqueUnobstructedMoveInTheSameWindowIsAccepted() = runBlocking {
        val original = row(1).copy(windowId = 4)
        val moved = original.copy(top = 160, bottom = 180)
        nodes = listOf(original)
        control.execute(ScreenAction("screen_observe", buildJsonObject {}))
        val observation = control.currentSnapshot()!!
        fun confirm(vararg fresh: ScreenNode, partial: Boolean = false) =
            observation.confirmTarget(original, compactScreenTreeWithNodes(fresh.toList(), partial), 1080, 2400)
        assertEquals(moved, confirm(moved))
        assertNull(confirm(moved, moved.copy(top = 250, bottom = 280)))
        assertNull(confirm(moved, original.copy(text = "Delete", left = 21)))
        assertNull(confirm(moved, partial = true))
        assertNull(confirm(original.copy(windowId = 5)))
        assertNull(confirm(original.copy(enabled = false)))
        assertNull(confirm(original.copy(packageName = "other.app")))
        assertNull(observation.confirmTarget(original, compactScreenTreeWithNodes(nodes), 2400, 1080))
    }

    @Test fun approvalDelayCannotTurnOldIndexIntoTap() = runBlocking {
        val coldRoot = object : ScreenControlBackend by backend { override val ready = false }
        val screen = ScreenController(coldRoot, backend, { "offline" },
            treeCollector = { compactScreenTreeWithNodes(nodes) },
            confirmRoot = { nodes = listOf(row(0).copy(text = "Delete")); true })
        val before = ScreenTool("screen_observe", screen).call(buildJsonObject {}, env)
        val result = ScreenTool("screen_tap_element", screen).call(buildJsonObject {
            put("index", 0)
            put("observationId", before.structured!!.jsonObject.getValue("observationId"))
        }, env)
        assertEquals(JsonPrimitive("STALE_TARGET"), result.structured!!.jsonObject["code"])
        assertTrue(sent.isEmpty())
        assertNull(screen.currentSnapshot())
    }

    @Test fun scrollNeedsDirectionalEvidenceFromTheSameWindow() = runBlocking {
        val list = row(0).copy(scrollable = true, bottom = 2000, windowId = 8)
        val first = row(10).copy(windowId = 8)
        val second = row(15).copy(windowId = 8)
        suspend fun observe(vararg items: ScreenNode): ScreenObservationSnapshot {
            nodes = listOf(list) + items
            control.execute(ScreenAction("screen_observe", buildJsonObject {}))
            return control.currentSnapshot()!!
        }
        val down = ScreenAction("screen_scroll", buildJsonObject { put("direction", "down") })
        val start = observe(first, second)
        val end = observe(first.copy(top = 200, bottom = 229), second.copy(top = 350, bottom = 379))
        assertEquals(ScrollEvidence.MOVED, scrollEvidence(start, end, down))
        assertEquals(ScrollEvidence.OPPOSITE, scrollEvidence(end, start, down))
        val update = observe(first.copy(text = "clock"), second)
        assertEquals(ScrollEvidence.UNVERIFIED, scrollEvidence(start, update, down))
        val event = ScreenScrollEvent(2, 8, list.packageName, 0, 120)
        assertEquals(ScrollEvidence.MOVED, scrollEvidence(start, update, down, event))
        assertEquals(ScrollEvidence.UNVERIFIED, scrollEvidence(start, update, down, event.copy(windowId = 9)))
        assertEquals(ScrollEvidence.UNVERIFIED, scrollEvidence(end, start, down, event))
    }

    @Test fun batchRefusesUnfocusedPasswordAndWrongPackageWithoutEnteringText() = runBlocking {
        val editor = row(0).copy(editable = true, focused = true)
        val input = buildJsonObject { put("action", "screen_input_text"); put("text", "private") }
        for (unsafe in listOf(editor.copy(focused = false), editor.copy(password = true),
            editor.copy(packageName = "other.app"))) {
            nodes = listOf(unsafe)
            sent.clear()
            val result = batch(launch, input)
            assertTrue(result.isError)
            assertEquals(ToolEffect.APPLIED, result.effect)
            assertEquals(listOf("app_launch"), sent)
            assertFalse(result.text.contains("private"))
        }
    }

    @Test fun tapWithoutPriorObservationCannotSendInputAcrossApplications() = runBlocking {
        val tap = buildJsonObject { put("action", "screen_tap"); put("x", 20); put("y", 25) }
        val input = buildJsonObject { put("action", "screen_input_text"); put("text", "draft") }
        onSend = {
            nodes = listOf(row(0).copy(packageName = "other.app", editable = true, focused = true))
            ToolResult(effect = ToolEffect.APPLIED)
        }
        val result = batch(tap, input)
        assertTrue(result.isError)
        assertEquals(ToolEffect.APPLIED, result.effect)
        assertEquals(listOf("screen_tap"), sent)
        assertEquals(JsonPrimitive("STALE_TARGET"), result.structured!!.jsonObject["code"])
    }

    @Test fun indexedPasswordEditorCannotBeWrittenByEitherBackend() = runBlocking {
        nodes = listOf(row(0).copy(editable = true, focused = true, password = true))
        val before = ScreenTool("screen_observe", control).call(buildJsonObject {}, env)
        val result = ScreenTool("screen_input_text", control).call(buildJsonObject {
            put("index", 0)
            put("observationId", before.structured!!.jsonObject.getValue("observationId"))
            put("text", "draft")
        }, env)
        assertTrue(result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
        assertTrue(sent.isEmpty())
    }

    @Test fun launchTextMustAppearInTheRequestedApp() = runBlocking {
        nodes = listOf(row(0).copy(packageName = "com.example.shop.fake", text = "Results"))
        val result = batch(launch, buildJsonObject {
            put("action", "screen_wait"); put("waitForText", "Results"); put("timeoutMs", 500)
        })
        assertTrue(result.isError)
        assertEquals(JsonPrimitive("WAIT_TIMEOUT"), result.structured!!.jsonObject["code"])
        assertEquals(listOf("app_launch"), sent)
    }

    @Test fun autoCaptureDoesNotRunOnPartialTreesOrAfterActions() = runBlocking {
        val screen = ScreenController(backend, backend, { "offline" },
            treeCollector = { compactScreenTreeWithNodes(emptyList(), sourceTruncated = true) })
        val interactive = ToolEnv("vision", "s", "c", false, { _, _ -> })
        ScreenTool("screen_observe", screen) { true }.call(buildJsonObject {}, interactive)
        nodes = emptyList()
        ScreenTool("screen_tap", control) { true }.call(buildJsonObject { put("x", 1); put("y", 2) }, interactive)
        ScreenTool("screen_wait", control) { true }.call(buildJsonObject { put("durationMs", 100) }, interactive)
        assertEquals(listOf("screen_tap"), sent)
    }

    @Test fun unknownWriteOrRejectedSubmitNeverAdvancesTheBatch() = runBlocking {
        nodes = listOf(row(0).copy(editable = true, focused = true))
        for (effect in listOf(ToolEffect.UNKNOWN, ToolEffect.APPLIED)) {
            sent.clear()
            onSend = { ToolResult(structured = buildJsonObject { put("submitted", false) }, effect = effect) }
            val result = batch(buildJsonObject {
                put("action", "screen_input_text"); put("text", "query"); put("submit", true)
            }, enter)
            assertTrue(result.isError)
            assertEquals(effect, result.effect)
            assertEquals(listOf("screen_input_text"), sent)
        }
    }

    @Test fun badLaterStepPreventsAllWrites() {
        for (step in listOf(launch, buildJsonObject { put("action", "screen_wait"); put("waitForText", " ") },
            buildJsonObject { put("action", "screen_input_text"); put("text", "x"); put("index", 0) },
            buildJsonObject { put("action", "screen_tap"); put("x", 1000); put("y", 2); put("coordinateSpace", "normalized") })) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { batch(launch, step) } }
        }
        assertTrue(sent.isEmpty())
    }

    @Test fun explicitTaskScopeRequiresAllBatchCapabilities() {
        val definition = FrozenDefinition(
            "host/screen_actions", "screen_actions", "screen_actions", "steps", "{}",
            Risk.DEVICE_CONTROL, Source.FIRST_PARTY, "host", "1", 1, false, "screen", false, null,
        )
        val groups = setOf(TaskToolGroup.SCREEN_INPUT, TaskToolGroup.SCREEN_READ, TaskToolGroup.DEVICE_ACTION)
        for (missing in groups) assertFalse(TaskToolScope(groups - missing).allows(definition))
        assertTrue(TaskToolScope(groups).allows(definition))
    }

    @Test fun automaticImageRequiresInteractiveVisionAndCompleteEmptyTree() = runBlocking {
        val interactive = ToolEnv("vision", "s", "c", false, { _, _ -> })
        val tool = ScreenTool("screen_observe", control) { it == "vision" }
        var protected = false
        onSend = {
            ToolResult(structured = buildJsonObject { put("protectedBlackScreen", protected) }, effect = ToolEffect.NONE)
                .withContent(listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", byteArrayOf(1))))
        }
        val empty = buildJsonObject {}
        tool.call(empty, interactive)
        nodes = listOf(row(0).copy(password = true, visible = false))
        tool.call(empty, interactive)
        nodes = emptyList()
        ScreenTool("screen_observe", control) { true }.call(empty, env)
        ScreenTool("screen_observe", control).call(empty, interactive)
        tool.call(buildJsonObject { put("includeScreenshot", false) }, interactive)
        assertTrue(sent.isEmpty())
        val result = tool.call(empty, interactive)
        assertEquals(listOf("screen_capture"), sent)
        assertEquals(1, result.content.size)
        assertEquals(JsonPrimitive(true), result.structured!!.jsonObject["autoScreenshot"])
        protected = true
        val blocked = tool.call(empty, interactive)
        assertTrue(blocked.content.isEmpty())
        assertEquals(JsonPrimitive(true), blocked.structured!!.jsonObject["protectedBlackScreen"])
        assertEquals(JsonPrimitive(false), blocked.structured!!.jsonObject["autoScreenshot"])
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun eventDrivenSettleReadsOnceAndBoundsContinuousUpdates() = runTest {
        val activity = ScreenActivity()
        var reads = 0
        onSend = {
            activity.changed()
            ToolResult(effect = ToolEffect.APPLIED)
        }
        val screen = ScreenController(backend, backend, { "offline" },
            treeCollector = { reads++; compactScreenTreeWithNodes(nodes) },
            afterActionPolicy = DefaultScreenAfterActionPolicy, activityProvider = { activity })
        val tap = ScreenAction("screen_tap", buildJsonObject { put("x", 10); put("y", 20) })
        screen.execute(tap)
        assertEquals(150L, testScheduler.currentTime)
        assertEquals(1, reads)
        val start = testScheduler.currentTime
        val updates = launch { repeat(15) { delay(20); activity.changed() } }
        screen.execute(tap)
        assertEquals(260L, testScheduler.currentTime - start)
        assertEquals(2, reads)
        updates.cancel()
        val stale = activity.sequence()
        activity.scrolled(2, "other.app", 0, 2)
        assertNotNull(activity.scrollSince(stale))
        assertNull(activity.scrollSince(activity.sequence()))
    }

    @Test fun ocrClipsAndRescalesToOriginalDisplayPixels() {
        val line = requireNotNull(ocrLine("  返回  ", ScreenBounds(-8, 25, 80, 228), 100, 200, 300, 600))
        assertEquals(JsonPrimitive("返回"), line["text"])
        assertEquals("[0,75,240,600]", line["bounds"].toString())
        assertNull(ocrLine(" ", ScreenBounds(1, 1, 3, 3), 5, 5, 10, 10))
        assertNull(ocrLine("out", ScreenBounds(5, 6, 8, 9), 5, 5, 10, 10))
    }

    @Test fun ocrIsOptInAndRejectsHiddenPasswordPartialAndChangingScreens() = runBlocking {
        val interactive = ToolEnv("vision", "s", "c", false, { _, _ -> })
        var reads = 0
        var protected = false
        var change = false
        val action = ScreenAction("screen_observe", buildJsonObject {}, mayAutoCapture = true,
            localOcr = LocalScreenOcr { _, _, _ -> reads++; buildJsonArray { add("确定") } })
        onSend = {
            if (change) nodes = listOf(row(7).copy(password = true))
            ToolResult(structured = buildJsonObject { put("protectedDisplay", protected) }, effect = ToolEffect.NONE)
                .withContent(listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", byteArrayOf(1))))
        }
        control.execute(action.copy(localOcr = null), interactive)
        control.execute(action, env)
        control.execute(action.copy(args = buildJsonObject { put("includeScreenshot", false) }), interactive)
        nodes = List(3, ::row)
        control.execute(action, interactive)
        nodes = listOf(row(1).copy(password = true, visible = false))
        control.execute(action, interactive)
        val partial = ScreenController(backend, backend, { "offline" },
            treeCollector = { compactScreenTreeWithNodes(emptyList(), sourceTruncated = true) })
        partial.execute(action, interactive)
        assertTrue(sent.isEmpty())
        for (case in listOf(listOf(row(0)), emptyList())) {
            nodes = case
            val result = control.execute(action, interactive)
            assertEquals(JsonPrimitive("确定"), result.structured!!.jsonObject.getValue("ocrLines").jsonArray.single())
            assertTrue(result.content.isEmpty())
        }
        protected = true
        assertTrue(control.execute(action, interactive).content.isEmpty())
        protected = false
        change = true
        val changed = control.execute(action, interactive)
        assertTrue(changed.isError)
        assertTrue(changed.content.isEmpty())
        assertEquals(2, reads)
        assertEquals(List(4) { "screen_capture" }, sent)
    }

    @Test fun ocrTimeoutOrNativeFailureKeepsFrameLocalAndCancellationPropagates() = runTest {
        val interactive = ToolEnv("vision", "s", "c", false, { _, _ -> })
        nodes = emptyList()
        onSend = { ToolResult(effect = ToolEffect.NONE)
            .withContent(listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", byteArrayOf(1)))) }
        suspend fun read(reader: LocalScreenOcr) = control.execute(
            ScreenAction("screen_observe", buildJsonObject {}, mayAutoCapture = true, localOcr = reader), interactive)
        for (result in listOf(read { _, _, _ -> kotlinx.coroutines.awaitCancellation() },
            read { _, _, _ -> error("reader offline") })) {
            assertFalse(result.isError)
            assertTrue(result.content.isEmpty())
            assertEquals(JsonPrimitive(true), result.structured!!.jsonObject["ocrUnavailable"])
        }
        try {
            read { _, _, _ -> throw kotlinx.coroutines.CancellationException("cancelled") }
            fail("Reader cancellation was swallowed")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            assertEquals("cancelled", cancelled.message)
        }
    }
}
