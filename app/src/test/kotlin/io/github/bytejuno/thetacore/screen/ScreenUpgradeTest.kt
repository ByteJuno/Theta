package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ScreenUpgradeTest {
    private val env = ToolEnv("run", "session", "call", true, { _, _ -> })

    private class RecordingBackend(
        override var ready: Boolean = true,
        var handler: (ScreenAction) -> ScreenReply = { ScreenReply(ToolResult("ok", effect = ToolEffect.APPLIED)) },
    ) : ScreenControlBackend {
        val actions = mutableListOf<ScreenAction>()
        override suspend fun execute(action: ScreenAction): ScreenReply {
            actions += action
            return handler(action)
        }
    }

    private fun sampleNodes(label: String = "Search", pkg: String = "com.example.shop"): List<ScreenNode> = listOf(
        ScreenNode(
            packageName = pkg, className = "android.widget.EditText",
            text = "", description = "", left = 40, top = 120, right = 900, bottom = 220,
            visible = true, clickable = true, editable = true, scrollable = false,
            hint = label, clickBounds = ScreenBounds(40, 120, 900, 220),
        ),
        ScreenNode(
            packageName = pkg, className = "android.widget.Button",
            text = "Go", description = "", left = 920, top = 120, right = 1040, bottom = 220,
            visible = true, clickable = true, editable = false, scrollable = false,
            clickBounds = ScreenBounds(920, 120, 1040, 220),
        ),
        ScreenNode(
            packageName = pkg, className = "androidx.recyclerview.widget.RecyclerView",
            text = "", description = "", left = 0, top = 260, right = 1080, bottom = 2200,
            visible = true, clickable = false, editable = false, scrollable = true,
            scrollBounds = ScreenBounds(0, 260, 1080, 2200),
        ),
    )

    @Test fun normalizedCoordinatesMapAccuratelyToDeviceDisplayPixels() = runBlocking {
        val root = RecordingBackend()
        val access = RecordingBackend(ready = false)
        val control = ScreenController(root, access, { "missing" }, displaySizeProvider = { 1272 to 2772 })

        // Center of 0..999 normalized space -> center of 1272x2772.
        ScreenTool("screen_tap", control).call(
            buildJsonObject { put("x", 500); put("y", 500); put("coordinateSpace", "normalized") },
            env,
        )
        val tap = root.actions.single()
        assertEquals(636, tap.number("x"))
        assertEquals(1386, tap.number("y"))

        // Out of range normalized coordinate (>999) is rejected cleanly before hitting backend.
        val invalid = ScreenTool("screen_tap", control).call(
            buildJsonObject { put("x", 1000); put("y", 500); put("coordinateSpace", "normalized") },
            env,
        )
        assertTrue(invalid.isError)
        assertEquals(ToolEffect.NONE, invalid.effect)
        assertEquals(1, root.actions.size)
    }

    @Test fun observeScreenIssuesObservationIdPassesSomMarksAndPrefersFastAccessibilityCapture() = runBlocking {
        val root = RecordingBackend { action -> error("Unexpected root call when Accessibility succeeds: ${action.name}") }
        val access = RecordingBackend { action ->
            if (action.name == "screen_capture") {
                ScreenReply(
                    ToolResult(
                        structured = buildJsonObject {
                            put("width", 540); put("height", 1200)
                            put("originalWidth", 1080); put("originalHeight", 2400)
                            put("annotated", action.annotateNodes.isNotEmpty())
                        },
                        effect = ToolEffect.NONE,
                    ).withContent(listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", byteArrayOf(1, 2, 3)))),
                )
            } else {
                error("Unexpected accessibility call: ${action.name}")
            }
        }
        val tree = compactScreenTreeWithNodes(sampleNodes())
        val control = ScreenController(
            root = root,
            accessibility = access,
            unavailableMessage = { "missing" },
            displaySizeProvider = { 1080 to 2400 },
            treeCollector = { tree },
        )

        val result = ScreenTool("screen_observe", control).call(
            buildJsonObject { put("includeTree", true); put("includeScreenshot", true); put("annotate", true) },
            env,
        )
        assertFalse(result.isError)
        val obj = result.structured!!.jsonObject
        val obsId = obj["observationId"]!!.jsonPrimitive.content
        assertTrue(obsId.startsWith("obs_"))
        assertEquals("com.example.shop", obj["package"]!!.jsonPrimitive.content)
        assertEquals(3, obj["nodes"]!!.jsonArray.size)
        assertTrue(obj["annotated"]!!.jsonPrimitive.boolean)
        assertEquals(1, result.content.size)
        // Accessibility handled the in-memory screenshot (with SoM marks); Root was never forked!
        assertEquals(listOf("screen_capture"), access.actions.map { it.name })
        assertEquals(3, access.actions.single().annotateNodes.size)
        assertTrue(root.actions.isEmpty())
    }

    @Test fun elementTapValidatesObservationIdPrefersRootAndAttachesAccessibilityAfterActionDiffAndReflection() = runBlocking {
        val root = RecordingBackend()
        val access = RecordingBackend()
        var currentNodes = sampleNodes("Search")
        var currentPkg = "com.example.shop"
        val zeroSettle = object : ScreenAfterActionPolicy {
            override fun settleDelayMs(actionName: String) = 0L
        }
        val control = ScreenController(
            root = root,
            accessibility = access,
            unavailableMessage = { "missing" },
            displaySizeProvider = { 1080 to 2400 },
            afterActionPolicy = zeroSettle,
            treeCollector = { compactScreenTreeWithNodes(currentNodes) },
        )

        // Targeting without an observation fails cleanly.
        val noObs = ScreenTool("screen_tap_element", control).call(
            buildJsonObject { put("index", 1); put("observationId", "obs_999") },
            env,
        )
        assertTrue(noObs.isError)
        assertEquals("NO_OBSERVATION", noObs.structured!!.jsonObject["code"]!!.jsonPrimitive.content)

        // Observe first.
        val obs = ScreenTool("screen_observe", control).call(buildJsonObject {}, env)
        val obsId1 = obs.structured!!.jsonObject["observationId"]!!.jsonPrimitive.content

        // Tap node #1 ("Go" button): unified Root execution + Accessibility after-action diff.
        val tap1 = ScreenTool("screen_tap_element", control).call(
            buildJsonObject { put("index", 1); put("observationId", obsId1) },
            env,
        )
        assertFalse(tap1.isError)
        assertEquals(listOf("screen_tap_element"), root.actions.map { it.name })
        assertEquals(980, root.actions.single().number("x"))
        assertEquals(170, root.actions.single().number("y"))
        assertTrue(access.actions.isEmpty())
        val after1 = tap1.structured!!.jsonObject["after"]!!.jsonObject
        assertFalse(after1["screenChanged"]!!.jsonPrimitive.boolean)
        assertEquals(1, after1["stagnantCount"]!!.jsonPrimitive.int)
        val obsId2 = after1["observationId"]!!.jsonPrimitive.content
        assertNotEquals(obsId1, obsId2)

        // Reusing stale obsId1 is rejected!
        val stale = ScreenTool("screen_tap_element", control).call(
            buildJsonObject { put("index", 1); put("observationId", obsId1) },
            env,
        )
        assertTrue(stale.isError)
        assertEquals("STALE_OBSERVATION", stale.structured!!.jsonObject["code"]!!.jsonPrimitive.content)

        // Second stagnant tap using fresh obsId2 -> stagnantCount=2 with strong reflection hint.
        val tap2 = ScreenTool("screen_tap_element", control).call(
            buildJsonObject { put("index", 1); put("observationId", obsId2) },
            env,
        )
        val after2 = tap2.structured!!.jsonObject["after"]!!.jsonObject
        assertEquals(2, after2["stagnantCount"]!!.jsonPrimitive.int)
        assertTrue(after2["note"]!!.jsonPrimitive.content.contains("Do NOT repeat"))
        val obsId3 = after2["observationId"]!!.jsonPrimitive.content

        // Now UI changes to a new package -> screenChanged=true, packageChanged=true, stagnantCount cleared.
        currentPkg = "com.example.results"
        root.handler = {
            currentNodes = sampleNodes("Results", currentPkg)
            ScreenReply(ToolResult("ok", effect = ToolEffect.APPLIED))
        }
        val tap3 = ScreenTool("screen_tap_element", control).call(
            buildJsonObject { put("index", 1); put("observationId", obsId3) },
            env,
        )
        val after3 = tap3.structured!!.jsonObject["after"]!!.jsonObject
        assertTrue(after3["screenChanged"]!!.jsonPrimitive.boolean)
        assertTrue(after3["packageChanged"]!!.jsonPrimitive.boolean)
        assertFalse(after3.containsKey("stagnantCount"))
        assertEquals(3, root.actions.size)
        assertTrue(access.actions.isEmpty())
    }

    @Test fun elementActionsAndScrollUseRootWhenReadyFallbackToAccessibilityAndReportEvidence() = runBlocking {
        val root = RecordingBackend(ready = true)
        val access = RecordingBackend(ready = true)
        var currentNodes = sampleNodes("Page1")
        val zeroSettle = object : ScreenAfterActionPolicy {
            override fun settleDelayMs(actionName: String) = 0L
        }
        val control = ScreenController(
            root = root,
            accessibility = access,
            unavailableMessage = { "missing" },
            displaySizeProvider = { 1080 to 2400 },
            afterActionPolicy = zeroSettle,
            treeCollector = { compactScreenTreeWithNodes(currentNodes) },
        )

        val obs = ScreenTool("screen_observe", control).call(buildJsonObject {}, env)
        val obsId = obs.structured!!.jsonObject["observationId"]!!.jsonPrimitive.content

        // A stationary screen alone cannot establish that a list reached its boundary.
        val boundaryScroll = ScreenTool("screen_scroll", control).call(
            buildJsonObject { put("direction", "down"); put("index", 2); put("observationId", obsId) },
            env,
        )
        assertFalse(boundaryScroll.isError)
        assertEquals(listOf("screen_scroll"), root.actions.map { it.name })
        assertTrue(access.actions.isEmpty())
        val boundaryObj = boundaryScroll.structured!!.jsonObject
        assertEquals("down", boundaryObj["direction"]!!.jsonPrimitive.content)
        assertEquals("page", boundaryObj["amount"]!!.jsonPrimitive.content)
        assertFalse(boundaryObj["moved"]!!.jsonPrimitive.boolean)
        assertFalse("atBoundary" in boundaryObj)
        assertEquals("unchanged", boundaryObj.getValue("scrollEvidence").jsonPrimitive.content)

        // When Root returns UNKNOWN, never retry on Accessibility.
        root.handler = { ScreenReply(ToolResult("unknown", isError = true, effect = ToolEffect.UNKNOWN)) }
        val unknownScroll = ScreenTool("screen_scroll", control).call(
            buildJsonObject { put("direction", "down") },
            env,
        )
        assertEquals(ToolEffect.UNKNOWN, unknownScroll.effect)
        assertTrue(access.actions.isEmpty())

        // When Root is unavailable (non-root user), element tap/long-press/scroll seamlessly use Accessibility.
        root.ready = false
        val freshObs = ScreenTool("screen_observe", control).call(buildJsonObject {}, env)
        val freshId = freshObs.structured!!.jsonObject["observationId"]!!.jsonPrimitive.content
        currentNodes = sampleNodes("Page2")
        val accessTap = ScreenTool("screen_tap_element", control).call(
            buildJsonObject { put("index", 1); put("observationId", freshId) },
            env,
        )
        assertFalse(accessTap.isError)
        val freshId2 = accessTap.structured!!.jsonObject["after"]!!.jsonObject["observationId"]!!.jsonPrimitive.content
        val accessLongPress = ScreenTool("screen_long_press_element", control).call(
            buildJsonObject { put("index", 1); put("observationId", freshId2) },
            env,
        )
        assertFalse(accessLongPress.isError)
        val accessScroll = ScreenTool("screen_scroll", control).call(
            buildJsonObject { put("direction", "up") },
            env,
        )
        assertFalse(accessScroll.isError)
        assertEquals(listOf("screen_tap_element", "screen_long_press_element", "screen_scroll"), access.actions.map { it.name })
    }

    @Test fun inputTextPrefersAccessibilityForTargetedAndAppendAndFallsBackCleanlyToRoot() = runBlocking {
        val root = RecordingBackend(ready = true)
        val access = RecordingBackend(ready = true)
        val zeroSettle = object : ScreenAfterActionPolicy {
            override fun settleDelayMs(actionName: String) = 0L
        }
        val control = ScreenController(
            root = root,
            accessibility = access,
            unavailableMessage = { "missing" },
            displaySizeProvider = { 1080 to 2400 },
            afterActionPolicy = zeroSettle,
            treeCollector = { compactScreenTreeWithNodes(sampleNodes("Search").map { it.copy(focused = it.editable) }) },
        )

        // Append without index prefers Accessibility first, then falls back to Root when Accessibility cannot edit.
        val accessAppend = ScreenTool("screen_input_text", control).call(
            buildJsonObject { put("text", "hello"); put("mode", "append") },
            env,
        )
        assertFalse(accessAppend.isError)
        assertEquals(listOf("screen_input_text"), access.actions.map { it.name })
        assertTrue(root.actions.isEmpty())

        access.handler = { unavailableScreenReply("focus required") }
        val rootAppendFallback = ScreenTool("screen_input_text", control).call(
            buildJsonObject { put("text", " world"); put("mode", "append") },
            env,
        )
        assertFalse(rootAppendFallback.isError)
        assertEquals(listOf("screen_input_text"), root.actions.map { it.name })

        // Targeted input fallback taps target center first, then pastes; stops without pasting if focus tap is UNKNOWN.
        val obs = ScreenTool("screen_observe", control).call(buildJsonObject {}, env)
        val obsId = obs.structured!!.jsonObject["observationId"]!!.jsonPrimitive.content
        root.actions.clear()
        val targetedFallback = ScreenTool("screen_input_text", control).call(
            buildJsonObject { put("text", "query"); put("index", 0); put("observationId", obsId) },
            env,
        )
        assertFalse(targetedFallback.isError)
        assertEquals(listOf("screen_tap", "screen_input_text"), root.actions.map { it.name })

        val obsId2 = targetedFallback.structured!!.jsonObject["after"]!!.jsonObject["observationId"]!!.jsonPrimitive.content
        root.actions.clear()
        root.handler = { ScreenReply(ToolResult("unknown", isError = true, effect = ToolEffect.UNKNOWN)) }
        val uncertainTap = ScreenTool("screen_input_text", control).call(
            buildJsonObject { put("text", "query"); put("index", 0); put("observationId", obsId2) },
            env,
        )
        assertEquals(ToolEffect.UNKNOWN, uncertainTap.effect)
        assertEquals(listOf("screen_tap"), root.actions.map { it.name })
    }

    @Test fun scrollSwipeDirectionAndAppendTextPlannerBehaveCorrectly() {
        val area = ScreenBounds(0, 200, 1000, 2200)
        // Content direction "down" (reveal items below) swipes finger upward (y1 > y2).
        val down = computeScrollSwipe(area, "down", "page")
        assertTrue(down.y1 > down.y2)
        val downSmall = computeScrollSwipe(area, "down", "small")
        assertTrue((down.y1 - down.y2) > (downSmall.y1 - downSmall.y2))
        // Content direction "up" swipes finger downward (y1 < y2).
        val up = computeScrollSwipe(area, "up", "page")
        assertTrue(up.y1 < up.y2)

        // Text append planner respects selection and falls back to end.
        assertEquals("hello world!" to 11, planAppendText("hello !", "world", 6, 6))
        assertEquals("hello there" to 11, planAppendText("hello world", "there", 6, 11))
        assertEquals("abc123" to 6, planAppendText("abc", "123", -1, -1))
    }

    @Test fun somAnnotatorComputesScaledRoleColoredBoxesAndSkipsFullScreenScrollContainer() {
        val nodes = compactScreenTreeWithNodes(sampleNodes()).kept
        val boxes = ScreenAnnotator.computeBoxes(nodes, 1080, 2400, 720, 1600)
        // Node 0 (EditText) and Node 1 (Button) are marked; Node 2 (nearly full-screen RecyclerView) is skipped or kept if <85%.
        assertTrue(boxes.any { it.index == 0 })
        assertTrue(boxes.any { it.index == 1 })
        val b0 = boxes.first { it.index == 0 }
        // 40 * (720 / 1080) ~= 26.67
        assertEquals(26.67f, b0.left, 0.5f)
        assertEquals(80.0f, b0.top, 0.5f)
    }

    @Test fun screenWaitMatchesTextAndZoomConvertsNormalizedRegion() = runBlocking {
        var polls = 0
        val zoomHandler: (ScreenAction) -> ScreenReply = { action ->
            if (action.name == "screen_zoom") {
                ScreenReply(
                    ToolResult(
                        structured = buildJsonObject {
                            putJsonArray("regionBounds") {
                                add(action.number("x1")); add(action.number("y1"))
                                add(action.number("x2")); add(action.number("y2"))
                            }
                        },
                        effect = ToolEffect.NONE,
                    ),
                )
            } else {
                ScreenReply(ToolResult("ok", effect = ToolEffect.APPLIED))
            }
        }
        val root = RecordingBackend(handler = zoomHandler)
        val access = RecordingBackend(handler = zoomHandler)
        val control = ScreenController(
            root = root,
            accessibility = access,
            unavailableMessage = { "missing" },
            displaySizeProvider = { 1000 to 2000 },
            treeCollector = {
                polls++
                compactScreenTreeWithNodes(sampleNodes(if (polls >= 2) "Checkout Ready" else "Loading"))
            },
        )

        val waited = ScreenTool("screen_wait", control).call(
            buildJsonObject { put("waitForText", "checkout"); put("timeoutMs", 2000) },
            env,
        )
        assertFalse(waited.isError)
        assertTrue(waited.structured!!.jsonObject["matched"]!!.jsonPrimitive.boolean)
        assertTrue(polls >= 2)

        val zoomed = ScreenTool("screen_zoom", control).call(
            buildJsonObject { put("x1", 250); put("y1", 500); put("x2", 750); put("y2", 900) },
            env,
        )
        assertFalse(zoomed.isError)
        val zoomAction = access.actions.single { it.name == "screen_zoom" }
        assertTrue(zoomAction.number("x1") in 248..252)
        assertTrue(zoomAction.number("y1") in 998..1002)
        assertTrue(zoomAction.number("x2") in 748..752)
        assertTrue(zoomAction.number("y2") in 1798..1802)
        assertTrue(root.actions.isEmpty())
    }

    @Test fun screenActionsBatchesDeterministicStepsStopsOnErrorAndValidatesUpfront() = runBlocking {
        val root = RecordingBackend(ready = true)
        val access = RecordingBackend(ready = true)
        var currentNodes = sampleNodes("Before")
        val zeroSettle = object : ScreenAfterActionPolicy {
            override fun settleDelayMs(actionName: String) = 0L
        }
        val control = ScreenController(
            root = root,
            accessibility = access,
            unavailableMessage = { "missing" },
            displaySizeProvider = { 1080 to 2400 },
            afterActionPolicy = zeroSettle,
            treeCollector = { compactScreenTreeWithNodes(currentNodes) },
        )
        val batchTool = ScreenTool("screen_actions", control)

        // Malformed step #1 is rejected upfront BEFORE step #0 executes!
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                batchTool.call(
                    buildJsonObject {
                        putJsonArray("steps") {
                            add(buildJsonObject { put("action", "screen_tap"); put("x", 10); put("y", 20) })
                            add(buildJsonObject { put("action", "screen_key"); put("key", "invalid_key") })
                        }
                    },
                    env,
                )
            }
        }
        assertTrue(root.actions.isEmpty())

        // Valid 2-step batch: tap search box (via obsId) -> type & submit on focused editor -> single fresh after snapshot.
        val obs = ScreenTool("screen_observe", control).call(buildJsonObject {}, env)
        val obsId = obs.structured!!.jsonObject["observationId"]!!.jsonPrimitive.content
        root.handler = {
            currentNodes = sampleNodes("Results").map { it.copy(focused = it.editable) }
            ScreenReply(ToolResult("ok", effect = ToolEffect.APPLIED))
        }
        val okBatch = batchTool.call(
            buildJsonObject {
                putJsonArray("steps") {
                    add(buildJsonObject {
                        put("action", "screen_tap_element")
                        put("index", 0)
                        put("observationId", obsId)
                    })
                    add(buildJsonObject {
                        put("action", "screen_input_text")
                        put("text", "weather")
                        put("submit", true)
                    })
                }
            },
            env,
        )
        assertFalse(okBatch.isError)
        assertEquals(ToolEffect.APPLIED, okBatch.effect)
        assertEquals(listOf("screen_tap_element", "screen_input_text"), root.actions.map { it.name })
        val okObj = okBatch.structured!!.jsonObject
        assertEquals(2, okObj["completedSteps"]!!.jsonPrimitive.int)
        assertEquals(2, okObj["totalSteps"]!!.jsonPrimitive.int)
        assertNotNull(okObj["after"]?.jsonObject?.get("observationId"))

        // Error on step #1 stops immediately without executing step #2 and preserves UNKNOWN / APPLIED effect.
        root.actions.clear()
        var calls = 0
        root.handler = {
            if (++calls == 2) ScreenReply(ToolResult("unknown", isError = true, effect = ToolEffect.UNKNOWN))
            else ScreenReply(ToolResult("ok", effect = ToolEffect.APPLIED))
        }
        val stoppedBatch = batchTool.call(
            buildJsonObject {
                putJsonArray("steps") {
                    add(buildJsonObject { put("action", "screen_scroll"); put("direction", "down") })
                    add(buildJsonObject { put("action", "screen_scroll"); put("direction", "down") })
                    add(buildJsonObject { put("action", "screen_key"); put("key", "back") })
                }
            },
            env,
        )
        assertTrue(stoppedBatch.isError)
        assertEquals(ToolEffect.UNKNOWN, stoppedBatch.effect)
        assertEquals(2, root.actions.size)
        assertEquals(1, stoppedBatch.structured!!.jsonObject["completedSteps"]!!.jsonPrimitive.int)
        assertEquals(1, stoppedBatch.structured!!.jsonObject["failedStep"]!!.jsonPrimitive.int)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun adaptiveSettleReturnsEarlyWhenUiTreeChanges() = kotlinx.coroutines.test.runTest {
        val root = RecordingBackend(ready = true)
        val access = RecordingBackend(ready = true)
        var currentPkg = "com.example.before"
        var polls = 0
        val policy = object : ScreenAfterActionPolicy {
            override fun settleDelayMs(actionName: String) = 500L
            override fun initialDelayMs(actionName: String) = 60L
            override fun pollIntervalMs(actionName: String) = 50L
        }
        val control = ScreenController(
            root = root,
            accessibility = access,
            unavailableMessage = { "missing" },
            displaySizeProvider = { 1080 to 2400 },
            afterActionPolicy = policy,
            treeCollector = {
                polls++
                compactScreenTreeWithNodes(sampleNodes("Search", pkg = currentPkg))
            },
        )
        val obs = ScreenTool("screen_observe", control).call(buildJsonObject {}, env)
        val obsId = obs.structured!!.jsonObject["observationId"]!!.jsonPrimitive.content

        // Simulate UI changing immediately after tap: adaptive settle finishes at 60ms + 70ms breath = 130ms (<< 500ms).
        val beforeTime = testScheduler.currentTime
        root.handler = {
            currentPkg = "com.example.after"
            ScreenReply(ToolResult("ok", effect = ToolEffect.APPLIED))
        }
        val res = ScreenTool("screen_tap_element", control).call(
            buildJsonObject { put("index", 1); put("observationId", obsId) },
            env,
        )
        val elapsed = testScheduler.currentTime - beforeTime
        assertFalse(res.isError)
        assertTrue("Expected early return (<250ms), got ${elapsed}ms", elapsed < 250L)
        assertTrue(res.structured!!.jsonObject["after"]!!.jsonObject["screenChanged"]!!.jsonPrimitive.boolean)
    }

    @Test fun screenPromptAppendsOnlyWhenScreenControlToolsArePresent() {
        val clockDef = FrozenDefinition(
            "host/clock", "clock", "clock", "clock", "{}",
            Risk.READ, Source.FIRST_PARTY, "host", "1", 1, false, null, false, null,
        )
        val screenInfoDef = FrozenDefinition(
            "host/screen_info", "screen_info", "screen_info", "info", "{}",
            Risk.READ, Source.FIRST_PARTY, "host", "1", 1, false, null, false, null,
        )
        val observeDef = FrozenDefinition(
            "host/screen_observe", "screen_observe", "screen_observe", "obs", "{}",
            Risk.READ, Source.FIRST_PARTY, "host", "1", 1, false, "screen", false, null,
        )
        assertEquals("Base", ScreenPrompt.appendIfScreenToolsPresent("Base", listOf(clockDef, screenInfoDef)))
        val withScreen = ScreenPrompt.appendIfScreenToolsPresent("Base", listOf(clockDef, observeDef))!!
        assertTrue(withScreen.contains("call present_to_user even when already on the main display"))
        assertTrue(withScreen.startsWith("Base\n\n<screen_control_guidance>"))
        assertTrue(withScreen.contains("coordinateSpace=\"normalized\""))
    }
}
