package io.github.bytejuno.thetacore.subagent

import io.github.bytejuno.thetacore.agent.run.ToolCallAncestry
import io.github.bytejuno.thetacore.agent.run.AgentRunHooks
import io.github.bytejuno.thetacore.agent.run.MemoryRunJournal
import io.github.bytejuno.thetacore.agent.run.RunIdentity
import io.github.bytejuno.thetacore.agent.protocol.chatRequest
import io.github.bytejuno.thetacore.agent.protocol.ModelExecutionMode
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.plugin.HostSubagentRunTool
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

internal val primary = ModelRef("cloud", "standard")
internal val secondary = ModelRef("local", "compact")
internal val sampleCatalog = ProviderCatalog(listOf(
    ConfiguredProvider(ProviderConnection("cloud", "Cloud", "https://cloud.example.org"),
        listOf(EnabledModel("standard", "Standard", reasoningLevels = listOf("low", "medium", "high")),
            EnabledModel("image", chat = false, image = true))),
    ConfiguredProvider(ProviderConnection("local", "Local", "https://local.example.org"),
        listOf(EnabledModel("compact", "Compact", reasoningLevels = listOf("low", "medium")))),
    ConfiguredProvider(ProviderConnection("off", "Off", "https://off.example.org", enabled = false),
        listOf(EnabledModel("disabled"))),
), ModelBindings(primary))

class BuiltinSubagentsTest {
    private fun result(text: String) = subagentRunResult("child", "run", SubagentStatus.COMPLETED, text)
    private val task = subagentTask("draft")
    private val policy = SubagentPreferences(model = secondary, reasoning = "medium", parallel = 2, steps = 8)
    private fun runtime() = BuiltinSubagents(policy, {}) { sampleCatalog }

    @Test fun previewBoundariesPreserveSurrogatePairsAndNeverShortenWorkerInput() = runBlocking<Unit> {
        val runtime = runtime()
        val exact = "a".repeat(2046) + "😀"
        val cut = "a".repeat(2047) + "😀tail"
        val prompts = listOf(exact, cut, exact + "more")
        val receipts = runtime.run("utf", "home", prompts.map { subagentTask(it) }) { request ->
            assertEquals(prompts[taskIndex], request.prompt)
            result("ok")
        }
        assertEquals(3, receipts.size)
        val rows = runtime.batches("home").getValue("utf")
        assertEquals(listOf(exact, "a".repeat(2047), exact), rows.map { it.prompt })
        assertEquals(listOf(false, true, true), rows.map { it.promptTruncated })
        val model = "m".repeat(159) + "😀"
        val tracked = TaskProgress(Subtask("prompt", model)) {}.finish(result("ok")) as TrackedResult
        assertEquals("m".repeat(159), tracked.metrics().getValue("model").jsonPrimitive.content)
        assertEquals("x".repeat(127), ("x".repeat(127) + "😀").taskPreview(128))
    }

    @Test fun batchListSeparatesActiveSuccessAndIssuesWithoutDisclosingText() = runBlocking<Unit> {
        withTimeout(5000) {
            val runtime = runtime()
            val release = CompletableDeferred<Unit>()
            fun batches(session: String) = requireNotNull(runtime.manage(session, "list", null, null).structured)
                .jsonObject.getValue("batches").jsonArray
            val batch = async {
                runtime.runResumable("mixed", "home", List(6) { subagentTask("secret prompt $it") }, List(6) { null },
                    dependencies = List(6) { if (it == 5) listOf(2) else emptyList() }) { _, _ ->
                    when (taskIndex) {
                        0 -> { release.await(); result("secret answer") }
                        1 -> subagentRunResult("private", "run", SubagentStatus.PAUSED, "", "secret reason")
                        2 -> subagentRunResult("private", "run", SubagentStatus.CANCELLED, "")
                        3 -> subagentRunResult("private", "run", SubagentStatus.FAILED, "")
                        4 -> result("secret answer")
                        else -> error("Blocked child must not run")
                    }
                }
            }
            runtime.observe("home", "mixed").first { rows -> rows.size == 6 && rows.first().active && rows.drop(1).none { it.active } }
            val live = batches("home").single().jsonObject
            assertEquals(1, live.getValue("active").jsonPrimitive.int)
            assertEquals(1, live.getValue("completed").jsonPrimitive.int)
            assertEquals(listOf(2, 3, 4, 6), live.getValue("issueTasks").jsonArray.map { it.jsonPrimitive.int })
            assertTrue(batches("other").isEmpty())
            release.complete(Unit)
            batch.await()
            val done = batches("home").single().jsonObject
            assertEquals(0, done.getValue("active").jsonPrimitive.int)
            assertEquals(2, done.getValue("completed").jsonPrimitive.int)
            assertEquals(live["issueTasks"], done["issueTasks"])
            assertEquals(setOf("batch_id", "tasks", "active", "completed", "issueTasks"), done.keys)
            assertFalse(done.toString().contains("secret"))
            runtime.run("ok", "other", listOf(task)) { result("secret answer") }
            val ok = batches("other").single().jsonObject
            assertEquals(1, ok.getValue("completed").jsonPrimitive.int)
            assertFalse("issueTasks" in ok)
        }
    }

    @Test fun managementFlagsIncompletePreviewsWithoutSplittingEmojiOrLeakingSiblingOutput() = runBlocking<Unit> {
        val runtime = runtime()
        val prefix = "a".repeat(4095)
        val reason = "b".repeat(511)
        val original = subagentRunResult("child", "run", SubagentStatus.FAILED, prefix + "😀tail", reason + "😀cause")
        val receipts = runtime.run("batch", "home", listOf(task, subagentTask("other"))) { request ->
            if (request.prompt == "draft") original else result("sibling")
        }
        assertEquals(original.outputText, receipts.first().outputText)
        assertEquals(original.reason, receipts.first().reason)
        fun row(action: String, number: Int) = requireNotNull(runtime.manage("home", action, "batch", number).structured)
            .jsonObject.getValue("tasks").jsonArray.single().jsonObject
        val first = row("result", 1)
        assertEquals(prefix, first.getValue("outputPreview").jsonPrimitive.content)
        assertTrue(first.getValue("outputTruncated").jsonPrimitive.boolean)
        assertTrue(first.keys.indexOf("outputTruncated") < first.keys.indexOf("outputPreview"))
        assertFalse(first.toString().contains("sibling"))
        val status = row("status", 1)
        assertEquals(reason, status.getValue("reason").jsonPrimitive.content)
        assertTrue(status.getValue("reasonTruncated").jsonPrimitive.boolean)
        assertFalse("outputPreview" in status || "outputTruncated" in status)
        val second = row("result", 2)
        assertEquals("sibling", second.getValue("outputPreview").jsonPrimitive.content)
        assertFalse(second.getValue("outputTruncated").jsonPrimitive.boolean)
        assertFalse("reasonTruncated" in second)
        assertTrue(runtime.manage("other", "result", "batch", 1).isError)
    }

    @Test fun backgroundReceiptsOnlyDescribeAppliedContextAndNeverIncludeParentText() = runBlocking<Unit> {
        withTimeout(5000) {
            val runtime = runtime()
            val ready = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val job = async {
                runtime.run("receipt", "home", listOf(task, subagentTask("private second"), subagentTask("unknown"))) {
                    when (taskIndex) {
                        0 -> {
                            contextApplied(true, 3)
                            ready.complete(Unit)
                            release.await()
                        }
                        1 -> contextApplied(false, 0)
                    }
                    result("child answer")
                }
            }
            fun row(action: String, number: Int) = requireNotNull(runtime.manage("home", action, "receipt", number).structured)
                .jsonObject.getValue("tasks").jsonArray.single().jsonObject
            ready.await()
            val live = row("status", 1)
            assertTrue(live.getValue("readonly").jsonPrimitive.boolean)
            assertEquals(3, live.getValue("inheritedTurns").jsonPrimitive.int)
            assertFalse("outputPreview" in live || "prompt" in live)
            assertTrue(runtime.manage("other", "status", "receipt", 1).isError)
            release.complete(Unit)
            job.await()
            for (action in listOf("status", "result")) {
                val first = row(action, 1)
                assertEquals(live["readonly"], first["readonly"])
                assertEquals(live["inheritedTurns"], first["inheritedTurns"])
                val second = row(action, 2)
                assertFalse(second.getValue("readonly").jsonPrimitive.boolean)
                assertEquals(0, second.getValue("inheritedTurns").jsonPrimitive.int)
                assertFalse(second.toString().contains("private second"))
                val unknown = row(action, 3)
                assertFalse("readonly" in unknown || "inheritedTurns" in unknown)
            }
        }
    }

    @Test fun liveBoardNoteSurvivesPreparationButNotSubmissionAndNeverChangesScope() = runBlocking<Unit> {
        val runtime = runtime()
        val identity = RunIdentity("chain", "child", "run", unattended = true)
        val ready = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val job = async {
            runtime.run("batch", "home", listOf(task)) {
                bind("child", "run")
                val hook = hooks(AgentRunHooks.NONE)
                val log = journal(MemoryRunJournal())
                val initial = chatRequest("model") { system = "unchanged" }
                assertSame(initial, hook.beforeModelRequest(identity, 0, initial))
                ready.complete(Unit)
                proceed.await()
                log.submitted(initial.requestId, "target", ModelExecutionMode.GENERATION_ONLY)
                assertEquals(LiveNoteState.WAITING, snapshot().liveNote)
                assertSame(initial, hook.beforeModelRequest(identity.copy(runId = "wrong"), 1, initial))
                val draft = hook.beforeModelRequest(identity, 1, chatRequest("model"))
                val rebuilt = chatRequest("model") { system = "unchanged" }
                val outgoing = hook.beforeModelRequest(identity, 1, rebuilt)
                assertEquals(draft.messages, outgoing.messages)
                assertEquals(Role.USER, outgoing.messages.single().role)
                assertTrue((outgoing.messages.single().parts.single() as ContentPart.Text).text.endsWith("check dates"))
                assertEquals(rebuilt.system, outgoing.system)
                assertSame(rebuilt.tools, outgoing.tools)
                assertTrue(rebuilt.messages.isEmpty())
                log.submitted(outgoing.requestId, "target", ModelExecutionMode.GENERATION_ONLY)
                assertEquals(LiveNoteState.SUBMITTED, snapshot().liveNote)
                assertSame(initial, hook.beforeModelRequest(identity, 2, initial))
                result("done")
            }
        }
        withTimeout(5000) { ready.await() }
        assertFalse(runtime.offerLiveNote("other", "batch", 1, "no"))
        assertFalse(runtime.offerLiveNote("home", "batch", 2, "no"))
        assertFalse(runtime.offerLiveNote("home", "batch", 1, "x".repeat(SUBAGENT_NOTE_LIMIT + 1)))
        assertFalse(runtime.offerNote("home", "batch", 1, "queue is closed"))
        val accepted = List(8) { async(Dispatchers.Default) { runtime.offerLiveNote("home", "batch", 1, "check dates") } }.awaitAll()
        assertEquals(1, accepted.count { it })
        assertFalse(runtime.manage("home", "status", "batch", 1).structured.toString().contains("check dates"))
        proceed.complete(Unit)
        job.await()
        assertEquals(LiveNoteState.SUBMITTED, runtime.batches("home").getValue("batch").single().liveNote)
        assertFalse(runtime.offerLiveNote("home", "batch", 1, "late"))
    }

    @Test fun unattendedAndFinishedWorkersCannotReceiveLiveNotes() = runBlocking<Unit> {
        val runtime = runtime()
        for (attended in listOf(false, true)) {
            val call = "batch-$attended"
            runtime.runResumable(call, "home", listOf(task), listOf(null), attended = attended) { _, _ ->
                bind("child", "run")
                hooks(AgentRunHooks.NONE).beforeModelRequest(RunIdentity("chain", "child", "run", true), 0, chatRequest("m"))
                val activity = lastActivity
                assertEquals(attended, runtime.offerLiveNote("home", call, 1, "note"))
                assertEquals(activity, lastActivity)
                result("done")
            }
            val row = runtime.batches("home").getValue(call).single()
            assertEquals(if (attended) LiveNoteState.DISCARDED else null, row.liveNote)
        }
    }

    private fun bridgeFor(execute: suspend (SubagentTaskRequest) -> SubagentRunResult) =
        object : SessionBridge {
            override suspend fun runSubagent(request: SubagentTaskRequest) = execute(request)
            override suspend fun runSubagents(requests: List<SubagentTaskRequest>) = error("bypassed scheduler")
            override suspend fun createSession(title: String?) = error("unused")
            override suspend fun listSessions(limit: Int) = error("unused")
            override suspend fun sendMessage(sessionId: String, text: String, blobs: List<BlobRef>) = error("unused")
        }

    @Test fun userChoiceAppliesToTheActualToolRequestAndPreservesToolScope() = runBlocking {
        val captured = mutableListOf<SubagentTaskRequest>()
        val bridge = bridgeFor { captured.add(it); result(it.prompt) }
        val tool = HostSubagentRunTool(runtime()) { bridge }
        val env = ToolEnv("run", "home", "call", false, { _, _ -> })
        val response = tool.call(buildJsonObject {
            put("prompt", "write")
            put("provider_id", "cloud")
            put("model_id", "standard")
            put("reasoning_level", "high")
            put("max_steps", 100)
            putJsonArray("allowed_tools") { add("host/clock") }
        }, env)
        assertFalse(response.isError)
        val sent = captured.single()
        assertEquals(secondary, ModelRef(sent.providerId!!, sent.modelId!!))
        assertEquals("medium", sent.reasoningLevel)
        assertEquals(8, sent.maxSteps)
        assertEquals(setOf("host/clock"), sent.allowedTools)
        assertEquals("home", sent.parentSessionId)
    }

    @Test fun singleSlotHandoffSharesOnlyBoundedDirectOutputsWithoutChangingToolScope() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            runtime.save(policy.copy(parallel = 1))
            val captured = mutableListOf<SubagentTaskRequest>()
            val bridge = bridgeFor {
                captured.add(it)
                result(when (it.prompt) {
                    "one" -> "a".repeat(2046) + "😀" + "hidden tail"
                    "two" -> "quoted\"\ntext"
                    "private" -> "unrelated"
                    else -> "merged"
                })
            }
            val tool = HostSubagentRunTool(runtime) { bridge }
            assertTrue(tool.spec.inputSchema.toString().contains("depends_on"))
            val args = Json.parseToJsonElement("""{"tasks":[{"prompt":"one"},{"prompt":"two"},
                {"prompt":"private"},{"prompt":"join","depends_on":[1,2],"allowed_tools":["host/clock"]},
                {"prompt":"review","depends_on":[4]}]}""").jsonObject
            assertFalse(tool.call(args, ToolEnv("run", "home", "call", false, { _, _ -> })).isError)
            val join = captured.single { it.prompt.startsWith("join") }
            assertEquals(setOf("host/clock"), join.allowedTools)
            assertNull(join.systemPrompt)
            val data = Json.parseToJsonElement(join.prompt.substringAfterLast('\n')).jsonObject
            assertEquals(setOf("1", "2"), data.keys)
            assertEquals("a".repeat(2046) + "…", data.getValue("1").jsonPrimitive.content)
            assertEquals("quoted\"\ntext", data.getValue("2").jsonPrimitive.content)
            assertEquals("""{"4":"merged"}""", captured.single { it.prompt.startsWith("review") }.prompt.substringAfterLast('\n'))
            assertEquals(SubagentActivity(), runtime.activity.value)
        }
    }

    @Test fun oneParentNoteTargetsOnlyTheQueuedMemberAndPreservesItsScope() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            val release = CompletableDeferred<Unit>()
            val captured = mutableListOf<SubagentTaskRequest>()
            val tool = HostSubagentRunTool(runtime) { bridgeFor {
                captured.add(it)
                if (it.prompt == "first") release.await()
                result("evidence")
            } }
            fun env(session: String = "home", unattended: Boolean = false) =
                ToolEnv("run", session, "batch", unattended, { _, _ -> })
            val tasks = Json.parseToJsonElement("""{"tasks":[{"prompt":"first"},
                {"prompt":"second","depends_on":[1],"allowed_tools":["host/clock"]},
                {"prompt":"third","depends_on":[1]}]}""").jsonObject
            val batch = async { tool.call(tasks, env()) }
            runtime.activity.first { it.running == 1 }
            val note = "z".repeat(SUBAGENT_NOTE_LIMIT)
            fun send(number: Int = 2, id: String = "batch", text: String = note) = buildJsonObject {
                put("action", "send"); put("batch_id", id); put("task_number", number); put("message", text)
            }
            assertTrue(tool.call(send(), env("other")).isError)
            assertTrue(tool.call(send(id = "wrong"), env()).isError)
            assertTrue(tool.call(send(1), env()).isError)
            assertTrue(tool.call(send(4), env()).isError)
            assertTrue(runCatching { tool.call(send(), env(unattended = true)) }.exceptionOrNull() is IllegalArgumentException)
            for (bad in listOf(send(text = "  "), send(text = note + "!"), send(0),
                JsonObject(send() - "task_number"), JsonObject(send() + ("task_number" to JsonPrimitive("2"))),
                JsonObject(send() + ("system_prompt" to JsonPrimitive("override"))))) {
                assertTrue(runCatching { tool.call(bad, env()) }.exceptionOrNull() is IllegalArgumentException)
            }
            val replies = List(8) { async(Dispatchers.Default) { tool.call(send(), env()) } }.awaitAll()
            assertEquals(1, replies.count { !it.isError && it.effect == ToolEffect.APPLIED })
            assertEquals(7, replies.count { it.isError && it.effect == ToolEffect.NONE })
            assertTrue(tool.call(send(text = "replace"), env()).isError)
            assertEquals(SupplementState.QUEUED, runtime.batches("home").getValue("batch")[1].supplement)
            val status = runtime.manage("home", "status", "batch", 2).structured.toString()
            assertTrue(status.contains("QUEUED"))
            assertFalse(status.contains(note))
            release.complete(Unit)
            assertFalse(batch.await().isError)
            assertEquals(SupplementState.INCLUDED, runtime.batches("home").getValue("batch")[1].supplement)
            val second = captured.single { it.prompt.startsWith("second") }
            assertEquals(1, second.prompt.split(note).size - 1)
            assertTrue(second.prompt.endsWith("""{"1":"evidence"}"""))
            assertEquals(setOf("host/clock"), second.allowedTools)
            assertNull(second.systemPrompt)
            assertEquals("home", second.parentSessionId)
            assertTrue(captured.filterNot { it === second }.none { note in it.prompt })
            assertTrue(tool.call(send(3), env()).isError)
        }
    }

    @Test fun stoppedQueueDiscardsItsNoteWithoutStartingOrReplaying() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            runtime.save(policy.copy(parallel = 1))
            val release = CompletableDeferred<Unit>()
            val batch = async {
                runtime.run("queued", "home", listOf(task, task)) {
                    release.await()
                    result(it.prompt)
                }
            }
            runtime.activity.first { it.running == 1 && it.waiting == 1 }
            assertTrue(runtime.offerNote("home", "queued", 2, "discard"))
            assertTrue(runtime.stop("home", "queued", 1))
            assertFalse(runtime.offerNote("home", "queued", 2, "late"))
            release.complete(Unit)
            assertEquals(SubagentStatus.CANCELLED, batch.await()[1].status)
            assertEquals(SupplementState.DISCARDED, runtime.batches("home").getValue("queued")[1].supplement)
            val next = runtime.run("next", "home", listOf(task, task)) { result(it.prompt) }
            assertEquals(listOf("draft", "draft"), next.map { it.outputText })
        }
    }

    @Test fun unattendedBatchNeverAcceptsAnInteractiveSupplement() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            runtime.save(policy.copy(parallel = 1))
            val release = CompletableDeferred<Unit>()
            val batch = async {
                runtime.runResumable("scheduled", "s", listOf(task, task), listOf(null, null), attended = false) { request, _ ->
                    release.await(); result(request.prompt)
                }
            }
            runtime.activity.first { it.running == 1 && it.waiting == 1 }
            assertNull(runtime.batches("s").getValue("scheduled")[1].supplement)
            assertFalse(runtime.offerNote("s", "scheduled", 2, "not admitted"))
            release.complete(Unit)
            assertEquals(listOf("draft", "draft"), batch.await().map { it.outputText })
        }
    }

    @Test fun invalidDependenciesRejectWholeBatchBeforeSubmission() = runBlocking {
        var calls = 0
        val bridge = bridgeFor { calls++; result("unexpected") }
        val runtime = runtime()
        val tool = HostSubagentRunTool(runtime) { bridge }
        val legacy = HostSubagentRunTool { bridge }
        val env = ToolEnv("run", "home", "call", false, { _, _ -> })
        fun args(value: String) = Json.parseToJsonElement("""{"tasks":[{"prompt":"a"},{"prompt":"b"},
            {"prompt":"c","depends_on":$value},{"prompt":"d"}]}""").jsonObject
        for (value in listOf("null", "1", "[0]", "[3]", "[4]", "[1,1]", "[\"1\"]", "[1.5]")) {
            assertTrue(value, runCatching { tool.call(args(value), env) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertFalse(legacy.spec.inputSchema.toString().contains("depends_on"))
        assertTrue(runCatching { legacy.call(args("[1]"), env) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, calls)
        assertTrue(runtime.batches("home").isEmpty())
    }

    @Test fun dependencyLabelsDoNotRefreshActivityOrReappearAfterFailure() {
        val published = mutableListOf<Int?>()
        val tracker = TaskProgress(Subtask("review")) { published += it.waitingForTask }
        val before = tracker.lastActivity
        tracker.notifyParent = { fail("A queue label is not worker activity") }
        tracker.awaitingTask(2)
        tracker.awaitingTask(2)
        tracker.awaitingTask(1)
        assertEquals(before, tracker.lastActivity)
        assertEquals(listOf(2, 1), published)
        tracker.notifyParent = {}
        tracker.interrupted("QUEUE_TIMEOUT", true)
        tracker.awaitingTask(1)
        assertNull(tracker.snapshot().waitingForTask)
        assertEquals(TaskStage.FAILED, tracker.snapshot().stage)
    }

    @Test fun waitingShowsTheCurrentDirectReceiptAndClearsBeforeExecution() = runBlocking<Unit> {
        withTimeout(5000) {
            val runtime = runtime()
            val gates = List(3) { CompletableDeferred<Unit>() }
            val batch = async {
                runtime.runResumable("handoff", "home", List(3) { subagentTask("private$it") },
                    List(3) { null }, dependencies = listOf(emptyList(), emptyList(), listOf(2, 1))) { _, _ ->
                    gates[taskIndex].await()
                    result("evidence")
                }
            }
            val rows = runtime.observe("home", "handoff")
            fun status() = requireNotNull(runtime.manage("home", "status", "handoff", 3).structured)
                .jsonObject.getValue("tasks").jsonArray.single().jsonObject
            rows.first { it.getOrNull(2)?.waitingForTask == 2 }
            assertEquals(2, status().getValue("waitingForTask").jsonPrimitive.int)
            assertFalse(status().toString().contains("private"))
            gates[1].complete(Unit)
            rows.first { it.getOrNull(2)?.waitingForTask == 1 }
            assertEquals(1, status().getValue("waitingForTask").jsonPrimitive.int)
            gates[0].complete(Unit)
            rows.first { it.getOrNull(2)?.stage == TaskStage.RUNNING }
            assertFalse("waitingForTask" in status())
            gates[2].complete(Unit)
            batch.await()
            assertFalse("waitingForTask" in status())
        }
    }

    @Test fun waitingForDependencyDoesNotTakeSlotAndCanBeStoppedIndividually() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            val ready = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val batch = async {
                runtime.runResumable("chain", "home", List(3) { subagentTask("task$it") },
                    List(3) { null }, dependencies = listOf(emptyList(), listOf(1), emptyList())) { request, _ ->
                    if (request.prompt == "task0") finish.await()
                    if (request.prompt == "task2") ready.complete(Unit)
                    result("done")
                }
            }
            ready.await()
            runtime.observe("home", "chain").first { it.getOrNull(1)?.waitingForTask == 1 }
            assertTrue(runtime.stop("home", "chain", 1))
            finish.complete(Unit)
            assertEquals(listOf(SubagentStatus.COMPLETED, SubagentStatus.CANCELLED, SubagentStatus.COMPLETED),
                batch.await().map { it.status })
            assertNull(runtime.batches("home").getValue("chain")[1].waitingForTask)
            assertEquals(SubagentActivity(), runtime.activity.value)
        }
    }

    @Test fun nonCompletedUpstreamBlocksDescendantsButNotIndependentSiblings() = runBlocking {
        withTimeout(5000) {
            for (status in listOf(SubagentStatus.FAILED, SubagentStatus.CANCELLED, SubagentStatus.PAUSED)) {
                val runtime = runtime()
                val started = mutableSetOf<String>()
                val outcomes = runtime.runResumable("batch", "home", List(4) { subagentTask("task$it") },
                    List(4) { null }, dependencies = listOf(emptyList(), listOf(1), listOf(2), emptyList())) { request, _ ->
                    started.add(request.prompt)
                    if (request.prompt == "task0") subagentRunResult("child", "run", status, "partial") else result("ok")
                }
                assertEquals(setOf("task0", "task3"), started)
                assertEquals(listOf(status, SubagentStatus.FAILED, SubagentStatus.FAILED, SubagentStatus.COMPLETED), outcomes.map { it.status })
                assertEquals("DEPENDENCY_NOT_COMPLETED #1: $status", outcomes[1].reason)
                val rows = runtime.batches("home").getValue("batch")
                assertEquals(listOf(null, DependencyBlock(1, status), DependencyBlock(2, SubagentStatus.FAILED), null),
                    rows.map { it.blockedBy })
                assertTrue(rows.all { it.waitingForTask == null })
                val metrics = (outcomes[1] as TrackedResult).metrics()
                assertEquals(1, metrics.getValue("blockedByTask").jsonPrimitive.int)
                val detail = requireNotNull(runtime.manage("home", "status", "batch", 3).structured)
                    .jsonObject.getValue("tasks").jsonArray.single().jsonObject
                assertEquals(2, detail.getValue("blockedByTask").jsonPrimitive.int)
                assertTrue(outcomes[2].sessionId.isEmpty())
                assertEquals(SubagentActivity(), runtime.activity.value)
            }
        }
    }

    @Test fun childSuppliedFailureTextCannotMarkItselfAsSkipped() {
        val tracker = TaskProgress(Subtask("test")) {}
        tracker.finish(subagentRunResult("", "", SubagentStatus.FAILED, "", "DEPENDENCY_NOT_COMPLETED #1: PAUSED"))
        assertNull(tracker.snapshot().blockedBy)
    }

    @Test fun stricterBudgetAndTemplateSettingsAreRetained() {
        val simple = subagentTask("small") { maxSteps = 2 }
        assertEquals(2, policy.applyTo(simple, sampleCatalog).maxSteps)
        val template = subagentTask("preset") { templateId = "analyst" }
        assertSame(template, policy.applyTo(template, sampleCatalog))
        assertNull(policy.copy(reasoning = "high").select(secondary, sampleCatalog).reasoning)
        assertEquals("medium", policy.select(primary, sampleCatalog).reasoning)
        assertEquals("standard", SubagentPreferences().applyTo(simple, sampleCatalog).modelId)
    }

    @Test fun unavailableOrImageOnlyModelsCannotStartAnyChildren() = runBlocking {
        var calls = 0
        for (model in listOf(ModelRef("cloud", "image"), ModelRef("off", "disabled"), ModelRef("removed", "compact"))) {
            val runtime = BuiltinSubagents(policy.copy(model = model), {}) { sampleCatalog }
            assertTrue(runCatching { runtime.run("one", "home", listOf(task)) { calls++; result("unexpected") } }.isFailure)
        }
        assertEquals(0, calls)
    }

    @Test fun simultaneousBatchesShareCapacityAndCancelWaitingWithoutLeakingSlots() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            val finish = CompletableDeferred<Unit>()
            val first = async { runtime.run("a", "chat", List(3) { subagentTask(it.toString()) }) {
                finish.await(); result(it.prompt)
            } }
            runtime.activity.first { it == SubagentActivity(2, 1) }
            val second = async { runtime.run("b", "other", listOf(task, task)) { error("over capacity") } }
            runtime.activity.first { it == SubagentActivity(2, 3) }
            second.cancelAndJoin()
            assertEquals(SubagentActivity(2, 1), runtime.activity.value)
            runtime.save(policy.copy(parallel = 1))
            assertEquals(2, runtime.activity.value.running)
            finish.complete(Unit)
            assertEquals(listOf("0", "1", "2"), first.await().map { it.outputText })
            assertEquals(SubagentActivity(), runtime.activity.value)
        }
    }

    @Test fun increasingTheLimitWakesTheNextJobAndCancellingReleasesEverySlot() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            val running = launch { runtime.run("busy", "chat", List(5) { task }) { awaitCancellation() } }
            runtime.activity.first { it == SubagentActivity(2, 3) }
            val rows = runtime.observe("chat", "busy").first()
            assertEquals(2, rows.count { it.stage == TaskStage.RUNNING })
            assertEquals(3, rows.count { it.stage == TaskStage.QUEUED })
            runtime.save(policy.copy(parallel = 3))
            runtime.activity.first { it == SubagentActivity(3, 2) }
            running.cancelAndJoin()
            assertEquals(SubagentActivity(), runtime.activity.value)
            assertTrue(runtime.observe("chat", "busy").first().isEmpty())
            assertEquals("fresh", runtime.run("busy", "chat", listOf(task)) { result("fresh") }.single().outputText)
        }
    }

    @Test fun disablingCancelsOnlyQueuedJobsWithoutStoppingAnActiveSibling() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            val finish = CompletableDeferred<Unit>()
            val running = async { runtime.run("batch", "chat", List(4) { task }) {
                finish.await(); result("ok")
            } }
            runtime.activity.first { it == SubagentActivity(2, 2) }
            runtime.save(policy.copy(enabled = false))
            runtime.activity.first { it == SubagentActivity(2, 0) }
            finish.complete(Unit)
            val outcomes = running.await()
            assertEquals(2, outcomes.count { it.status == SubagentStatus.COMPLETED })
            assertEquals(2, outcomes.count { it.status == SubagentStatus.CANCELLED })
            assertEquals(SubagentActivity(), runtime.activity.value)
        }
    }

    @Test fun failedSaveKeepsPreviousPolicyAndDisabledRuntimeStartsNothing() = runBlocking {
        val runtime = BuiltinSubagents(policy, { error("disk full") }) { sampleCatalog }
        assertTrue(runCatching { runtime.save(policy.copy(enabled = false)) }.isFailure)
        assertEquals(policy, runtime.preferences.value)
        val disabled = BuiltinSubagents(policy.copy(enabled = false), {}) { error("must not read catalog") }
        val failure = runCatching { disabled.run("off", "s", listOf(task)) { error("must not start") } }.exceptionOrNull()
        assertEquals("Built-in subagents disabled", failure?.message)
    }

    @Test fun nestedTaskCannotWaitForItsParentInSingleSlotMode() = runBlocking {
        val runtime = runtime()
        runtime.save(policy.copy(parallel = 1))
        withTimeout(5000) {
            runtime.run("parent", "s", listOf(task)) {
                withContext(ToolCallAncestry().withCall("parent").withCall("child")) {
                    val failure = runCatching { runtime.run("child", "s", listOf(task)) { result("nested") } }.exceptionOrNull()
                    assertEquals("Nested delegation is unavailable", failure?.message)
                }
                result("ok")
            }
        }
        assertEquals(SubagentActivity(), runtime.activity.value)
    }

    @Test fun idleDeadlineStartsOnAdmissionAndQueueHasOnlyTotalLimit() {
        val tracker = TaskProgress(Subtask("test")) {}
        val batch = DelegationBatch("s", "call", listOf(tracker))
        val sixMinutes = 360_000_000_000L
        assertTrue(batch.remainingMs(System.nanoTime() + sixMinutes, tracker, policy) > 0)
        tracker.running()
        assertEquals(300_000L, batch.remainingMs(tracker.lastActivity, tracker, policy))
        assertTrue(batch.remainingMs(tracker.lastActivity + sixMinutes, tracker, policy) <= 0)
        assertTrue(batch.remainingMs(tracker.lastActivity + sixMinutes, tracker, policy.copy(idleMinutes = 10)) > 0)
        assertTrue(batch.remainingMs(tracker.lastActivity + 6 * sixMinutes, tracker, policy) <= 0)
    }

    @Test fun mixedBatchPreservesOrderAndSuccessfulSibling() = runBlocking {
        val runtime = runtime()
        val pulses = java.util.concurrent.atomic.AtomicInteger()
        val results = runtime.runResumable("mix", "home", listOf(task, subagentTask("bad")),
            listOf(null, null), { pulses.incrementAndGet() }) { request, _ ->
            if (request.prompt == "bad") error("sensitive exception detail")
            result("ok")
        }
        assertEquals(listOf(SubagentStatus.COMPLETED, SubagentStatus.FAILED), results.map { it.status })
        assertEquals("ok", results.first().outputText)
        assertFalse(results.last().reason.contains("sensitive"))
        assertTrue(pulses.get() >= 4)
        assertTrue(runtime.manage("other", "result", "mix", null).isError)
        assertEquals(2, runtime.batches("home").getValue("mix").size)
        runtime.forget("home")
        assertTrue(runtime.batches("home").isEmpty())
    }

    @Test fun singleCancellationDoesNotCancelBatchOrLeakPermit() = runBlocking {
        val runtime = runtime()
        val ready = CompletableDeferred<Unit>()
        withTimeout(5_000) {
            val batch = async {
                runtime.run("cancel", "home", listOf(task, subagentTask("ok"))) { request ->
                    if (request.prompt == task.prompt) {
                        bind("child-x", "run-x")
                        ready.complete(Unit)
                        awaitCancellation()
                    }
                    result("done")
                }
            }
            ready.await()
            assertFalse(runtime.stop("other", "cancel", 0))
            assertTrue(runtime.stop("home", "cancel", 0))
            val outcomes = batch.await()
            assertEquals(SubagentStatus.CANCELLED, outcomes.first().status)
            assertEquals("child-x", outcomes.first().sessionId)
            assertEquals("done", outcomes.last().outputText)
            assertEquals(SubagentActivity(), runtime.activity.value)
        }
    }

    @Test fun cancellationDuringQueueingLeavesNoRunningJobs() = runBlocking {
        val runtime = runtime()
        runtime.save(policy.copy(parallel = 1))
        withTimeout(5000) {
            val started = CompletableDeferred<Unit>()
            val batch = async {
                runtime.run("queued", "home", listOf(task, task)) {
                    started.complete(Unit)
                    awaitCancellation()
                }
            }
            started.await()
            batch.cancelAndJoin()
            assertEquals(SubagentActivity(), runtime.activity.value)
            assertTrue(runtime.batches("home").getValue("queued").all { it.stage == TaskStage.CANCELLED })
        }
    }

    @Test fun boardCombinesLiveAndRecentBatchesOnlyForItsParent() = runBlocking {
        withTimeout(5000) {
            val runtime = runtime()
            runtime.run("old", "home", listOf(task)) { result("saved") }
            runtime.run("foreign", "other", listOf(task)) { result("private") }
            val job = launch { runtime.run("new", "home", listOf(task)) { awaitCancellation() } }
            val board = runtime.board("home")
            val active = board.first { it["new"]?.single()?.stage == TaskStage.RUNNING }
            assertEquals(setOf("old", "new"), active.keys)
            assertEquals("saved", active.getValue("old").single().output)
            assertTrue(runtime.stop("home", "new", 0))
            job.join()
            assertEquals(TaskStage.CANCELLED, board.first().getValue("new").single().stage)
            runtime.forget("home")
            assertTrue(board.first().isEmpty())
            assertEquals(setOf("foreign"), runtime.board("other").first().keys)
        }
    }
}
