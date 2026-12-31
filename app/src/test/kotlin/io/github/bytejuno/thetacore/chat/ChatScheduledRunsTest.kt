package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.automation.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

internal fun testArchive(channel: Boolean = false) =
    TaskArchiveKey(java.util.UUID.randomUUID().toString(), "Daily", 1777777777777L, channel)

class ChatScheduledRunsTest {
    @Test fun scopedTrialOffersOnlyItsOwnToolsAndRejectsAnUnlistedCall() = runBlocking {
        val store = AndroidAgentStore.open(Files.createTempDirectory("scheduled-limit").toFile(), BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val calls = AtomicInteger()
        fun fixture(name: String) = object : Tool {
            override val id = name
            override val spec = ToolSpec(id, "Local fixture", buildJsonObject { put("type", "object") }, risk = ToolRisk.READ)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                calls.incrementAndGet()
                return ToolResult("ok", effect = ToolEffect.NONE)
            }
        }
        try {
            val host = HostToolBridgeRoot(budget, fixture("clock")).initialize(
                policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store }
            val web = host.catalog.registerHost("host/web_fetch", "1", fixture("web_fetch"))
            host.catalog.registerHost("host/web_search", "1", fixture("web_search"))
            host.catalog.registerHost("host/terminal_exec", "1", fixture("terminal_exec"))
            host.catalog.registerHost("host/memory_search", "1", fixture("memory_search"))
            host.catalog.registerHost(TASK_PROGRESS_KEY, "1", TaskProgressTool())
            host.catalog.registerHost(TASK_REPORT_KEY, "1", TaskReportTool())
            val limited = TaskToolScope.WEB_ONLY
            assertFalse(limited.includeMemory)
            assertTrue(TaskToolScope().includeMemory)
            assertFalse(limited.allows(web.copy(source = Source.THIRD_PARTY)))
            assertFalse(limited.allows(web.copy(source = Source.MCP)))
            assertFalse(limited.allows(web.copy(owner = "another")))
            assertTrue(TaskToolScope(setOf(TaskToolGroup.MCP)).allows(web.copy(source = Source.MCP)))
            assertTrue(host.chatDefinitions("none", false, taskScope = TaskToolScope.NO_TOOLS).isEmpty())
            assertTrue(host.chatDefinitions("none", false, taskScope = TaskToolScope()).isEmpty())
            assertEquals(setOf(TASK_PROGRESS_KEY), host.chatDefinitions("cursor", false, scheduledTools = setOf(TASK_PROGRESS_KEY),
                taskScope = TaskToolScope.NO_TOOLS).map { it.toolKey }.toSet())
            assertTrue(host.chatDefinitions("ordinary", false).any { it.toolKey == "host/clock" })
            val seen = mutableListOf<Set<String>>()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials) = flow {
                    seen += request.tools.map { it.name }.toSet()
                    emit(Events.started("scope", request.model))
                    if (seen.size == 1) {
                        emit(Events.toolStart(0, "invalid", "host_clock"))
                        emit(Events.toolDelta(0, "{}")); emit(Events.end(0)); emit(Events.finished(FinishReason.TOOL_CALLS))
                    } else {
                        emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
            val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "scheduled"), ApiKeyCredentials("test"))
            val owner = ChatSessionOwner(scope, { host }, { error("interactive") },
                targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
            withTimeout(10_000) { owner.scheduledRuns.run("Read", ScheduledChatContext(snapshot,
                ChatPromptSnapshot(), ChatTaskPresence.None, testArchive(), toolScope = limited), { true }, {}) }
            assertTrue(seen.isNotEmpty())
            assertEquals(listOf(setOf("host_web_fetch", "host_web_search")), seen.distinct())
            assertEquals(0, calls.get())
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
    }

    @Test fun progressIsPrivateToEnabledScheduledRunsAndUsesTheLastSuccessfulMarker() = runBlocking {
        val store = AndroidAgentStore.open(Files.createTempDirectory("progress-kernel").toFile(), BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val host = HostToolBridgeRoot(budget).initialize(policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store }
            host.catalog.registerHost(TASK_PROGRESS_KEY, "1", TaskProgressTool())
            host.catalog.registerHost(TASK_REPORT_KEY, "1", TaskReportTool())
            val both = setOf(TASK_PROGRESS_KEY, TASK_REPORT_KEY)
            assertFalse(host.catalog.registeredDefinitions().any { it.toolKey == TASK_PROGRESS_KEY })
            assertFalse(host.chatDefinitions("ordinary", false).any { it.toolKey == TASK_PROGRESS_KEY })
            assertTrue(host.catalog.freezeSubset("child", setOf(TASK_PROGRESS_KEY)).isEmpty())
            val scheduled = host.chatDefinitions("no-children", false, subagents = false, scheduledTools = setOf(TASK_PROGRESS_KEY))
            assertFalse(scheduled.any { it.toolKey == TASK_REPORT_KEY })
            assertTrue(scheduled.any { it.toolKey == TASK_PROGRESS_KEY })
            val turns = AtomicInteger()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials) = flow {
                    val turn = turns.incrementAndGet()
                    assertEquals(turn <= 4, request.tools.any { it.name == "host_task_progress" })
                    assertEquals(turn <= 4, request.tools.any { it.name == "host_task_report" })
                    emit(Events.started("step-$turn", request.model))
                    if (turn <= 2) {
                        emit(Events.toolStart(0, "wire-$turn", "host_task_progress"))
                        emit(Events.toolDelta(0, buildJsonObject { put("progress", "chapter $turn") }.toString()))
                        emit(Events.end(0))
                        emit(Events.finished(FinishReason.TOOL_CALLS))
                    } else if (turn == 3) {
                        emit(Events.toolStart(0, "wire-$turn", "host_task_report"))
                        emit(Events.toolDelta(0, buildJsonObject { put("changed", false); put("summary", "All caught up") }.toString()))
                        emit(Events.end(0))
                        emit(Events.finished(FinishReason.TOOL_CALLS))
                    } else {
                        emit(Events.text(0, "Weekly recap")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
            val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "scheduled"), ApiKeyCredentials("test"))
            val extracted = CompletableDeferred<Unit>()
            val owner = ChatSessionOwner(scope, { host }, { error("no interactive snapshot") },
                onAssistantTurnCompleted = { _, _ -> extracted.complete(Unit) },
                targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
            store.createHistory("existing").close()
            owner.open().join()
            val original = requireNotNull(owner.state.value.sessionId)
            val ids = mutableListOf<String>()
            val archive = testArchive(channel = true)
            suspend fun run(enabled: Boolean) = withTimeout(12_000) {
                owner.scheduledRuns.run("Read", ScheduledChatContext(snapshot, ChatPromptSnapshot(), ChatTaskPresence.None, archive,
                    scheduledTools = if (enabled) both else emptySet()), { true }, { ids.add(it) })
            }
            assertEquals(ScheduledOutcome(ScheduledStatus.COMPLETE, "Weekly recap", "chapter 2", TaskReport(false, "All caught up")), run(true))
            val scheduledSession = ids.single()
            assertEquals(original, owner.state.value.sessionId)
            assertEquals(original, store.sessionMetadata.selectedChat())
            assertTrue(owner.state.value.messages.isEmpty())
            assertNull(owner.memoryConversation(scheduledSession))
            assertEquals(ScheduledOutcome(ScheduledStatus.COMPLETE, "Weekly recap"), run(false))
            assertEquals(2, ids.distinct().size)
            assertEquals(listOf(original), store.sessionIds())
            assertEquals(2L, owner.state.value.taskChannels.single().count)
            val page = owner.taskArchivePage(archive.taskId, true, "Daily recap", null)
            assertEquals(ids.reversed(), page.items.map { it.sessionId })
            owner.select(scheduledSession).join()
            assertEquals(scheduledSession, owner.state.value.sessionId)
            // Read-only preview does not pollute the regular chat list.
            assertEquals(listOf(original), store.sessionIds())
            assertNotNull(owner.state.value.archivedTask)
            assertTrue(owner.state.value.messages.isNotEmpty())
            assertNull(owner.memoryConversation(scheduledSession))
            // Explicit promotion adds it to regular chats and clears the preview banner.
            owner.promoteArchivedSession(scheduledSession).join()
            assertNull(owner.state.value.archivedTask)
            assertEquals(setOf(scheduledSession, original), store.sessionIds().toSet())
            assertFalse(extracted.isCompleted)
            assertEquals(5, turns.get())
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
    }

    @Test fun promoteOnReplyReuseSessionAndArchiveGuardrailsWorkEndToEnd() = runBlocking {
        val store = AndroidAgentStore.open(Files.createTempDirectory("scheduled-option-a").toFile(), BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val host = HostToolBridgeRoot(budget).initialize(policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store }
            val systemsSeen = mutableListOf<String>()
            val turns = AtomicInteger()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials) = flow {
                    systemsSeen += request.system.orEmpty()
                    val n = turns.incrementAndGet()
                    emit(Events.started("step-$n", request.model))
                    emit(Events.text(0, "Reply $n"))
                    emit(Events.end(0))
                    emit(Events.finished(FinishReason.STOP))
                }
            }
            val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "scheduled"), ApiKeyCredentials("test"))
            val owner = ChatSessionOwner(scope, { host }, { snapshot },
                targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
            store.createHistory("existing").close()
            owner.open().join()
            val original = requireNotNull(owner.state.value.sessionId)
            val createdGroup = store.sessionMetadata.createGroup("Briefings")
            assertTrue(store.sessionMetadata.updateProject(createdGroup, "Always use bullet points.", ""))
            val group = store.sessionMetadata.listGroups().single { it.id == createdGroup.id }

            val taskId = java.util.UUID.randomUUID().toString()
            val runIds = mutableListOf<String>()
            suspend fun runIsolated(at: Long) = withTimeout(10_000) {
                owner.scheduledRuns.run(
                    "Check news",
                    ScheduledChatContext(
                        snapshot, ChatPromptSnapshot(), ChatTaskPresence.None,
                        TaskArchiveKey(taskId, "Morning News", at, channel = true, groupId = group.id),
                        projectGroup = group,
                    ),
                    { true },
                    { runIds += it },
                )
            }
            runIsolated(1_700_000_001_000L)
            runIsolated(1_700_000_002_000L)
            runIsolated(1_700_000_003_000L)
            assertTrue(systemsSeen.all { "Always use bullet points." in it })
            assertEquals(listOf(original), store.sessionIds())

            // Previewing run 2 does not promote it; sending a follow-up promotes it straight into the bound group.
            owner.select(runIds[1]).join()
            assertNotNull(owner.state.value.archivedTask)
            assertEquals(listOf(original), store.sessionIds())
            owner.send("Tell me more").join()
            withTimeout(10_000) {
                while (owner.state.value.active) delay(20)
            }
            assertNull(owner.state.value.archivedTask)
            assertEquals(group.id, store.sessionMetadata.groupForSession(runIds[1])?.id)
            assertTrue(runIds[1] in store.sessionIds())

            // Retention pruning keeps newest 1 unpromoted (runIds[2]) and deletes oldest unpromoted (runIds[0]) while keeping promoted runIds[1].
            val pruned = owner.pruneTaskArchive(taskId, keepCount = 1)
            assertEquals(1, pruned)
            assertTrue(store.isSessionDeleted(runIds[0]))
            assertFalse(store.isSessionDeleted(runIds[1]))
            assertFalse(store.isSessionDeleted(runIds[2]))

            // Discarding an unpromoted unchanged run succeeds, while discarding a promoted run is refused.
            assertFalse(owner.discardArchivedSession(runIds[1]))
            assertTrue(owner.discardArchivedSession(runIds[2]))
            assertTrue(store.isSessionDeleted(runIds[2]))

            // Reuse-session mode appends subsequent scheduled runs onto the same session handle.
            val reuseTaskId = java.util.UUID.randomUUID().toString()
            val reuseSessions = mutableListOf<String>()
            var persistentId: String? = null
            repeat(2) { idx ->
                withTimeout(10_000) {
                    owner.scheduledRuns.run(
                        "Journal entry $idx",
                        ScheduledChatContext(
                            snapshot, ChatPromptSnapshot(), ChatTaskPresence.None,
                            TaskArchiveKey(reuseTaskId, "Journal", 1_700_000_010_000L + idx * 1000L, channel = true),
                            reuseSession = true,
                            reuseSessionId = persistentId,
                        ),
                        { true },
                        { persistentId = it; reuseSessions += it },
                    )
                }
            }
            assertEquals(1, reuseSessions.distinct().size)
            val reusedId = reuseSessions.first()
            store.openHistory(reusedId).use { disk ->
                assertEquals(4, disk.snapshot().messages.size)
            }
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
    }

    @Test fun scheduledKernelAllowsAllRisksInFullAutoAndRejectsOptInAskOrDeny() = runBlocking {
        for (risk in listOf(ToolRisk.READ, ToolRisk.WRITE, ToolRisk.DEVICE_CONTROL, ToolRisk.ROOT)) {
            val root = Files.createTempDirectory("scheduled-kernel").toFile()
            val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
            val budget = PluginExecutionBudget()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val calls = AtomicInteger()
            val tool = object : Tool {
                override val id = "clock"
                override val spec = ToolSpec(id, "Task fixture", buildJsonObject { put("type", "object") }, risk = risk)
                override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult { calls.incrementAndGet(); return ToolResult("ok", effect = ToolEffect.NONE) }
            }
            val host = HostToolBridgeRoot(budget, tool).initialize(policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO })) { store }
            val turns = AtomicInteger()
            val model = object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials) = flow {
                    assertEquals("scheduled", request.model)
                    assertTrue(request.system.orEmpty().contains("Bound persona"))
                    emit(Events.started("task", request.model))
                    if (turns.incrementAndGet() == 1) {
                        emit(Events.toolStart(0, "wire", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                        emit(Events.finished(FinishReason.TOOL_CALLS))
                    } else {
                        emit(Events.text(0, "Done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    }
                }
            }
            val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "scheduled"), ApiKeyCredentials("test"))
            val owner = ChatSessionOwner(scope, { host }, { error("Interactive model must not be used") },
                targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
            var session: String? = null
            try {
                val outcome = withTimeout(10_000) { owner.scheduledRuns.run("Read", ScheduledChatContext(snapshot,
                    ChatPromptSnapshot(persona = DataPersona("bound", "Bound", "Bound persona")), ChatTaskPresence.None,
                    testArchive()), { true }, { session = it }) }
                assertNotNull(session)
                assertNull(owner.state.value.sessionId)
                assertTrue(store.sessionIds().isEmpty())
                owner.select(requireNotNull(session)).join()
                assertTrue(owner.state.value.records.isNotEmpty())
                assertTrue(owner.state.value.records.values.all { it.input.unattended })
                assertEquals(1, calls.get())
                assertEquals(ScheduledStatus.COMPLETE, outcome.status)
                assertFalse(owner.state.value.active)
                owner.newSession().join() // Release the owner's history lease before reopening it.
                assertTrue(store.records().filter { it.input.sessionId == session }.all { it.input.unattended })
                store.openHistory(session!!).use { disk -> assertTrue(disk.page(null, 20).messages.isNotEmpty()) }
            } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
        }
        // Opt-in askTools still rejects in unattended scheduled runs.
        val root = Files.createTempDirectory("scheduled-ask-optin").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val calls = AtomicInteger()
        val tool = object : Tool {
            override val id = "clock"
            override val spec = ToolSpec(id, "Task fixture", buildJsonObject { put("type", "object") }, risk = ToolRisk.WRITE)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult { calls.incrementAndGet(); return ToolResult("ok", effect = ToolEffect.NONE) }
        }
        val host = HostToolBridgeRoot(budget, tool).initialize(
            policy = ApprovalPolicy(mode = { ApprovalMode.FULL_AUTO }, askTools = { setOf("host/clock") })
        ) { store }
        val turns = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow {
                emit(Events.started("task", request.model))
                if (turns.incrementAndGet() == 1) {
                    emit(Events.toolStart(0, "wire", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "Done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "scheduled"), ApiKeyCredentials("test"))
        val owner = ChatSessionOwner(scope, { host }, { error("Interactive model must not be used") },
            targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
        try {
            val outcome = withTimeout(10_000) { owner.scheduledRuns.run("Write", ScheduledChatContext(snapshot,
                ChatPromptSnapshot(), ChatTaskPresence.None, testArchive()), { true }, {}) }
            assertEquals(0, calls.get())
            assertEquals(ScheduledStatus.ATTENTION, outcome.status)
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
    }
}
