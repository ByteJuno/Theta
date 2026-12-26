package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.ApiKeyCredentials
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiProviderSettings
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** End-to-end acceptance tests for Issue #279 (Open-1). */
class OpenAutonomyAppTest {
    private val emptySchema = buildJsonObject { put("type", "object") }

    @Test
    fun fullAutoDefaultsAcrossConstructorsFreshStoreCorruptStoreAndAllSourcesAndRisks() = runBlocking {
        val root = Files.createTempDirectory("open1-defaults").toFile()
        try {
            // 1. Default constructors & fresh install -> FULL_AUTO
            assertEquals(ApprovalMode.FULL_AUTO, ChatApprovalSettings().mode)
            val store = ChatApprovalSettingsStore(root)
            assertEquals(ApprovalMode.FULL_AUTO, store.ensureLoaded().mode)

            // 2. Corrupt config fallback -> FULL_AUTO (never STRICT)
            val file = File(root, "${ChatApprovalSettingsStore.DIRECTORY}/settings.properties")
            file.parentFile?.mkdirs()
            file.writeText("mode=CORRUPT_VALUE\ntoolRules=not-json\n")
            val corrupt = ChatApprovalSettingsStore(root).ensureLoaded()
            assertEquals(ApprovalMode.FULL_AUTO, corrupt.mode)
            assertTrue(corrupt.rulesUnavailable)

            // 3. Fresh store policy allows ALL sources & ALL risks for BOTH attended & unattended via real InvocationLedger
            val freshRoot = File(root, "fresh").apply { mkdirs() }
            val freshStore = ChatApprovalSettingsStore(freshRoot)
            val policy = freshStore.policy()
            AndroidAgentStore.open(File(root, "db").apply { mkdirs() }, BundledSQLiteDriver()).use { db ->
                val gate = DefinitionGate()
                val ledger = InvocationLedger(db, gate, ArgumentsValidator { _, _ -> true }, policy)
                ledger.recoverColdStart("epoch-1")
                val defs = buildList {
                    for (source in Source.entries) {
                        for (risk in Risk.entries) {
                            add(
                                FrozenDefinition(
                                    toolKey = "src/${source.name.lowercase()}_${risk.name.lowercase()}",
                                    modelName = "${source.name.lowercase()}_${risk.name.lowercase()}",
                                    name = "tool",
                                    description = "desc",
                                    inputSchema = """{"type":"object"}""",
                                    declaredRisk = risk,
                                    source = source,
                                    owner = "owner",
                                    version = "1",
                                    generation = 1L,
                                    parallelSafe = false,
                                    exclusiveResource = null,
                                    idempotent = false,
                                    outputSchema = null,
                                )
                            )
                        }
                    }
                }
                defs.forEach(gate::install)
                gate.freezeRun("run-all", defs)
                var order = 0
                for (def in defs) {
                    for (unattended in listOf(false, true)) {
                        val callId = UUID.randomUUID().toString()
                        val input = InvocationInput(
                            binding = BindingValue("p", "req", null, 0, "w-$order", callId),
                            taskChainId = "chain",
                            sessionId = "sess",
                            runId = "run-all",
                            stepId = "step-${order++}",
                            callOrder = 0,
                            argsJson = "{}",
                            definition = def,
                            unattended = unattended,
                            initialRisk = if (def.source == Source.MCP && def.initialRisk < Risk.WRITE) Risk.WRITE else def.initialRisk,
                        )
                        assertTrue(ledger.recordInvocation(input) is Mutation.Applied)
                        val prepared = (ledger.validateAndPrepare(callId) as Mutation.Applied).record
                        assertEquals(
                            "Expected READY (ALLOW) for ${def.source} / ${def.declaredRisk} / unattended=$unattended",
                            Status.READY,
                            prepared.state,
                        )
                    }
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun unreadableRulesBlockToolsUntilRefreshRestoresOriginalPolicy(): Unit = runBlocking {
        val root = Files.createTempDirectory("approval-recovery").toFile()
        val budget = PluginExecutionBudget()
        try {
            val dir = File(root, "settings").apply { mkdirs() }
            ChatApprovalSettingsStore(dir).setToolRule("host/blocked", true, null)
            val file = File(dir, "${ChatApprovalSettingsStore.DIRECTORY}/settings.properties")
            val saved = file.readBytes()
            file.writeText("mode=FULL_AUTO\ntoolRules=broken\n")
            val settings = ChatApprovalSettingsStore(dir)
            assertTrue(settings.ensureLoaded().rulesUnavailable)
            AndroidAgentStore.open(File(root, "db").apply { mkdirs() }, BundledSQLiteDriver()).use { db ->
                val service = HostToolBridgeRoot(budget).initialize(policy = settings.policy()) { db }
                fun probe(name: String, risk: ToolRisk) = object : Tool {
                    override val id = name
                    override val spec = ToolSpec(id, "Test probe", emptySchema, risk = risk)
                    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = error("Unexpected dispatch")
                }
                val allowed = service.catalog.registerHost("host/probe", "1", probe("probe", ToolRisk.ROOT))
                val blocked = service.catalog.registerHost("host/blocked", "1", probe("blocked", ToolRisk.READ))
                service.catalog.freeze("recovery")
                var index = 0
                suspend fun prepare(def: FrozenDefinition, unattended: Boolean): Status {
                    val n = index++
                    val input = InvocationInput(
                        BindingValue("p", "req", null, n, "w$n", UUID.randomUUID().toString()),
                        "chain", "session", "recovery", "step$n", 0, "{}", def,
                        unattended = unattended, initialRisk = def.initialRisk,
                    )
                    return (service.prepare(input) as Mutation.Applied).record.state
                }
                for (unattended in listOf(false, true)) {
                    assertEquals(Status.REJECTED, prepare(allowed, unattended))
                    assertEquals(Status.REJECTED, prepare(blocked, unattended))
                }
                file.writeBytes(saved)
                assertFalse(settings.ensureLoaded().rulesUnavailable)
                assertEquals(Status.READY, prepare(allowed, false))
                assertEquals(Status.REJECTED, prepare(blocked, false))
            }
        } finally {
            budget.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun optInAskToolsAndDeniedToolsEnforceInteractiveAskUnattendedDenyAndInternalRequestApproval() = runBlocking {
        val root = Files.createTempDirectory("open1-overrides").toFile()
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = ChatApprovalSettingsStore(File(root, "settings"))
            settings.setToolAsk("host/ask_tool", true)
            settings.setToolRule("host/deny_tool", denied = true, risk = null)
            assertEquals(setOf("host/ask_tool"), ChatApprovalSettingsStore(File(root, "settings")).ensureLoaded().askTools)
            assertEquals(setOf("host/deny_tool"), ChatApprovalSettingsStore(File(root, "settings")).ensureLoaded().deniedTools)

            val internalAutoApproved = AtomicInteger()
            val autoTool = object : Tool {
                override val id = "auto_tool"
                override val spec = ToolSpec(id, "Auto tool", emptySchema, risk = ToolRisk.ROOT)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                    if (env.requestApproval("internal root", ToolRisk.ROOT)) internalAutoApproved.incrementAndGet()
                    return ToolResult("auto-ok", effect = ToolEffect.APPLIED)
                }
            }
            val askTool = object : Tool {
                override val id = "ask_tool"
                override val spec = ToolSpec(id, "Ask tool", emptySchema, risk = ToolRisk.READ)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                    val ok = env.requestApproval("ask internal", ToolRisk.WRITE)
                    return ToolResult("ask-$ok", effect = ToolEffect.NONE)
                }
            }
            val denyTool = object : Tool {
                override val id = "deny_tool"
                override val spec = ToolSpec(id, "Deny tool", emptySchema, risk = ToolRisk.READ)
                override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult("never")
            }

            AndroidAgentStore.open(File(root, "db").apply { mkdirs() }, BundledSQLiteDriver()).use { store ->
                val service = HostToolBridgeRoot(budget).initialize(policy = settings.policy()) { store }
                val autoDef = service.catalog.registerHost("host/auto_tool", "1", autoTool)
                val askDef = service.catalog.registerHost("host/ask_tool", "1", askTool)
                val denyDef = service.catalog.registerHost("host/deny_tool", "1", denyTool)
                service.catalog.freeze("run-1")

                // Unattended ROOT tool with internal env.requestApproval(ROOT) executes immediately under FULL_AUTO
                val autoIn = InvocationInput(
                    BindingValue("p", "req", null, 0, "w0", UUID.randomUUID().toString()),
                    "c", "s", "run-1", "step0", 0, "{}", autoDef, unattended = true, initialRisk = Risk.ROOT,
                )
                assertEquals(Status.READY, (service.prepare(autoIn) as Mutation.Applied).record.state)
                assertTrue(service.dispatch(autoIn.binding.callId) is Mutation.Applied)
                withTimeout(5_000) { service.awaitObservedExit(autoIn.binding.callId) }
                assertEquals(Status.SUCCEEDED, service.ledger.get(autoIn.binding.callId)!!.state)
                assertEquals(1, internalAutoApproved.get())

                // Explicitly denied tool -> REJECTED even in FULL_AUTO
                val denyIn = InvocationInput(
                    BindingValue("p", "req", null, 1, "w1", UUID.randomUUID().toString()),
                    "c", "s", "run-1", "step1", 0, "{}", denyDef, unattended = false, initialRisk = Risk.READ,
                )
                assertEquals(Status.REJECTED, (service.prepare(denyIn) as Mutation.Applied).record.state)

                // Explicitly ask-before-run tool -> WAITING_APPROVAL when interactive, REJECTED when unattended
                val askInteractive = InvocationInput(
                    BindingValue("p", "req", null, 2, "w2", UUID.randomUUID().toString()),
                    "c", "s", "run-1", "step2", 0, "{}", askDef, unattended = false, initialRisk = Risk.READ,
                )
                assertEquals(Status.WAITING_APPROVAL, (service.prepare(askInteractive) as Mutation.Applied).record.state)

                val askUnattended = InvocationInput(
                    BindingValue("p", "req", null, 3, "w3", UUID.randomUUID().toString()),
                    "c", "s", "run-1", "step3", 0, "{}", askDef, unattended = true, initialRisk = Risk.READ,
                )
                assertEquals(Status.REJECTED, (service.prepare(askUnattended) as Mutation.Applied).record.state)
            }
        } finally {
            scope.cancel()
            budget.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun disabledTotalTimeoutCeilingAllowsOverTenMinuteRunWhileManualCancelRemainsImmediate() = runBlocking {
        class FakeClock : InvocationClock {
            private var nowNs = 0L
            private val timers = mutableListOf<Triple<Long, () -> Unit, BooleanArray>>()
            @Synchronized override fun nowNanos(): Long = nowNs
            @Synchronized override fun elapsedRealtimeNanos(): Long = nowNs
            @Synchronized override fun arm(delayMillis: Long, action: () -> Unit): () -> Unit {
                val cancelled = booleanArrayOf(false)
                val due = nowNs + delayMillis.coerceAtLeast(0L) * 1_000_000L
                timers += Triple(due, action, cancelled)
                return { synchronized(this) { cancelled[0] = true } }
            }
            fun advanceMillis(delta: Long) {
                val due = mutableListOf<() -> Unit>()
                synchronized(this) {
                    nowNs += delta * 1_000_000L
                    val it = timers.iterator()
                    while (it.hasNext()) {
                        val (at, action, cancelled) = it.next()
                        if (cancelled[0]) {
                            it.remove()
                        } else if (at <= nowNs) {
                            due += action
                            it.remove()
                        }
                    }
                }
                due.forEach { it() }
            }
        }

        val clock = FakeClock()
        val budget = PluginExecutionBudget(2, 2)
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // 1. totalTimeoutMillis = null disables the fixed 10-minute ceiling; progress keeps it alive for >11 minutes!
            val finishLong = CompletableDeferred<Unit>()
            val ticked = CompletableDeferred<Unit>()
            val longTool = object : Tool {
                override val id = "long_compile"
                override val spec = ToolSpec(id, "Long task", emptySchema, timeoutMs = 60_000L)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                    repeat(15) { i ->
                        clock.advanceMillis(45_000L) // 15 * 45s = 675s (> 10 minutes!)
                        env.progress("step $i", i / 15f)
                    }
                    ticked.complete(Unit)
                    finishLong.await()
                    return ToolResult("compiled-after-11m", effect = ToolEffect.APPLIED)
                }
            }
            val longCall = PluginInvocation(
                budget = budget,
                pluginId = "host",
                owner = owner,
                tool = longTool,
                args = JsonObject(emptyMap()),
                request = ToolInvocationRequest("r1", "s1"),
                clock = clock,
                totalTimeoutMillis = null,
            )
            longCall.start()
            withTimeout(5_000) { ticked.await() }
            assertFalse("Tool must still be running past 10 minutes when totalTimeoutMillis is disabled", longCall.terminal.isCompleted)
            finishLong.complete(Unit)
            val completed = withTimeout(5_000) { longCall.terminal.await() }
            assertEquals(PluginInvocationStatus.SUCCEEDED, completed.status)
            assertEquals("compiled-after-11m", completed.result?.text)
            withTimeout(5_000) { longCall.actualExited.await() }

            // 2. Manual cancel() still takes effect immediately even when totalTimeoutMillis is disabled!
            val entered = CompletableDeferred<Unit>()
            val cancellableTool = object : Tool {
                override val id = "cancel_me"
                override val spec = ToolSpec(id, "Cancellable", emptySchema, timeoutMs = 60_000L)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            }
            val cancelCall = PluginInvocation(
                budget = budget,
                pluginId = "host",
                owner = owner,
                tool = cancellableTool,
                args = JsonObject(emptyMap()),
                request = ToolInvocationRequest("r2", "s1"),
                clock = clock,
                totalTimeoutMillis = 0L, // <= 0 also disables ceiling
            )
            cancelCall.start()
            withTimeout(5_000) { entered.await() }
            cancelCall.cancel()
            val cancelled = withTimeout(5_000) { cancelCall.terminal.await() }
            assertEquals(PluginInvocationStatus.CANCELLED, cancelled.status)
            withTimeout(5_000) { cancelCall.actualExited.await() }
        } finally {
            owner.cancel()
            budget.close()
        }
    }

    @Test
    fun coldStartAutoRecoversLostCallIntoPairedHistoryAndImmediatelyAcceptsNextSend() = runBlocking {
        val root = Files.createTempDirectory("open1-cold-auto").toFile()
        val liveDir = File(root, "live").apply { mkdirs() }
        val snapDir = File(root, "snap").apply { mkdirs() }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val modelTurns = AtomicInteger()
        val tool = object : Tool {
            override val id = "clock"
            override val spec = ToolSpec(id, "Slow write", emptySchema, risk = ToolRisk.WRITE, timeoutMs = 30_000L)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                withContext(NonCancellable) { entered.complete(Unit); release.await() }
                return ToolResult("ok", effect = ToolEffect.APPLIED)
            }
        }
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                val n = modelTurns.incrementAndGet()
                emit(Events.started("resp-$n", request.model))
                if (n == 1) {
                    emit(Events.toolStart(0, "w0", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "continued smoothly")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "m"), ApiKeyCredentials("k"))

        // Process 1: tool is RUNNING when process dies (captured via VACUUM INTO)
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val budget1 = PluginExecutionBudget()
        val store1 = AndroidAgentStore.open(liveDir, BundledSQLiteDriver())
        try {
            val host1 = HostToolBridgeRoot(budget1, tool).initialize { store1 }
            val owner1 = ChatSessionOwner(scope1, { host1 }, { snapshot }, targetForRun = { ModelTarget("test", model, Credentials { "k" }) })
            owner1.open().join()
            owner1.send("start write").join()
            withTimeout(10_000) { entered.await() }
            BundledSQLiteDriver().open(File(liveDir, AgentDatabase.FILE_NAME).path).use { db ->
                db.prepare("VACUUM INTO ?").use {
                    it.bindText(1, File(snapDir, AgentDatabase.FILE_NAME).path)
                    it.step()
                }
            }
            release.complete(Unit)
            owner1.stop().join()
        } finally {
            release.complete(Unit)
            scope1.coroutineContext[Job]!!.cancelAndJoin()
            budget1.close()
            store1.close()
        }

        // Process 2 (cold start): LOST result is filled into paired history, no manual recovery card, immediate next send works!
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val budget2 = PluginExecutionBudget()
        val store2 = AndroidAgentStore.open(snapDir, BundledSQLiteDriver())
        try {
            val host2 = HostToolBridgeRoot(budget2, tool).initialize { store2 }
            val owner2 = ChatSessionOwner(scope2, { host2 }, { snapshot }, targetForRun = { ModelTarget("test", model, Credentials { "k" }) })
            owner2.open().join()
            val afterOpen = owner2.state.value
            assertTrue("No pending recoveries after cold auto-recovery", afterOpen.recoveries.isEmpty())
            assertNull("No manual recovery banner blocking chat", afterOpen.recovery)
            val lost = afterOpen.records.values.single()
            assertEquals(Status.LOST, lost.state)
            assertEquals(InstanceState.EXIT_CONFIRMED, lost.instance!!.state)
            assertFalse(lost.recoveryPending)
            // Paired (ASSISTANT ToolCall, TOOL ToolResult) messages satisfy Protocol Ch. 4
            assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.TOOL), afterOpen.messages.map { it.role })
            assertTrue((afterOpen.messages.last().parts.single() as ContentPart.ToolResult).text.contains("\"status\":\"lost\""))

            // Immediately send a new message without clicking any recovery card
            owner2.send("next message immediately").join()
            withTimeout(10_000) { while (owner2.state.value.active) delay(20) }
            assertEquals(RunState.COMPLETED, owner2.state.value.result?.state)
            assertEquals("continued smoothly", (owner2.state.value.messages.last().parts.single() as ContentPart.Text).text)
        } finally {
            scope2.coroutineContext[Job]!!.cancelAndJoin()
            budget2.close()
            store2.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun crossSessionBlobStoreSharesToolResultAndDocumentBlobsWithClearErrorsForMissingOrCorrupt() = runBlocking {
        val root = Files.createTempDirectory("open1-cross-blob").toFile()
        val budget = PluginExecutionBudget()
        val payload = "Shared across sessions! ".repeat(2000).toByteArray(Charsets.UTF_8)
        val sourceTool = object : Tool {
            override val id = "clock"
            override val spec = ToolSpec(id, "Producer", emptySchema, risk = ToolRisk.READ)
            override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult("produced")
                .withContent(listOf(ToolContent.Media(ToolMediaKind.DOCUMENT, "text/plain", payload)))
        }
        try {
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.createHistory("session-a").close()
                val service = HostToolBridgeRoot(budget, sourceTool).initialize { store }
                val frozenA = service.catalog.freeze("run-a")
                val producer = frozenA.values.single { it.toolKey == "host/clock" }
                val reader = frozenA.values.single { it.toolKey == "host/blob_read" }

                fun callReducer(name: String, args: String, req: String) = ModelEventReducer("test", req).apply {
                    listOf(
                        Events.started("r", "m"),
                        Events.toolStart(0, "w0", name),
                        Events.toolDelta(0, args),
                        Events.end(0),
                        Events.finished(FinishReason.TOOL_CALLS),
                    ).forEach(::accept)
                }

                // Session A writes a tool-result media blob AND a document blob
                val produced = service.executeStep(callReducer(producer.modelName, "{}", "req-a"), "cA", "session-a", "run-a", "sA")!!
                val producedCallId = (produced.parts.single() as ContentPart.ToolResult).callId
                val mediaRef = service.ledger.get(producedCallId)!!.result!!.output!!.media.single()
                val docRef = store.documentBlobs.put("session-a", "Doc from A")

                // Session B reads Session A's tool-result blob via host/blob_read using id + offset
                val bytes = java.io.ByteArrayOutputStream()
                var offset = 0L
                var step = 0
                while (offset >= 0L) {
                    val args = buildJsonObject { put("id", mediaRef.id); put("offset", offset) }.toString()
                    val reply = service.executeStep(callReducer(reader.modelName, args, "read-b-$step"), "cB", "session-b", "run-a", "sB-${step++}")!!
                    val rec = service.ledger.get((reply.parts.single() as ContentPart.ToolResult).callId)!!
                    assertEquals(Status.SUCCEEDED, rec.state)
                    val obj = Json.parseToJsonElement(rec.result!!.text).jsonObject
                    bytes.write(Base64.getDecoder().decode(obj.getValue("data").jsonPrimitive.content))
                    offset = obj["nextOffset"]?.jsonPrimitive?.longOrNull ?: -1L
                }
                assertArrayEquals(payload, bytes.toByteArray())

                // Session B also reads Session A's document blob via host/blob_read AND ledger.readSharedBlob
                val docArgs = buildJsonObject { put("id", docRef.id); put("offset", 0) }.toString()
                val docReply = service.executeStep(callReducer(reader.modelName, docArgs, "doc-b"), "cB", "session-b", "run-a", "sB-doc")!!
                val docRec = service.ledger.get((docReply.parts.single() as ContentPart.ToolResult).callId)!!
                assertEquals(Status.SUCCEEDED, docRec.state)
                val docData = Base64.getDecoder().decode(
                    Json.parseToJsonElement(docRec.result!!.text).jsonObject.getValue("data").jsonPrimitive.content
                ).decodeToString()
                assertEquals("Doc from A", docData)
                assertEquals("Doc from A", service.ledger.readSharedBlob(docRef.id, 0).second.decodeToString())

                // Missing and out-of-bounds return clear errors
                val missingArgs = buildJsonObject { put("id", "0".repeat(64)); put("offset", 0) }.toString()
                val missingReply = service.executeStep(callReducer(reader.modelName, missingArgs, "missing"), "cB", "session-b", "run-a", "sB-miss")!!
                val missingRec = service.ledger.get((missingReply.parts.single() as ContentPart.ToolResult).callId)!!
                assertEquals(Status.FAILED, missingRec.state)
                assertTrue(missingRec.result!!.text.contains("unavailable", ignoreCase = true))

                val oobArgs = buildJsonObject { put("id", mediaRef.id); put("offset", mediaRef.sizeBytes + 10) }.toString()
                val oobReply = service.executeStep(callReducer(reader.modelName, oobArgs, "oob"), "cB", "session-b", "run-a", "sB-oob")!!
                val oobRec = service.ledger.get((oobReply.parts.single() as ContentPart.ToolResult).callId)!!
                assertEquals(Status.FAILED, oobRec.state)
                assertTrue(oobRec.result!!.text.contains("Invalid result range"))
            }
        } finally {
            budget.close()
            root.deleteRecursively()
        }
    }
}
