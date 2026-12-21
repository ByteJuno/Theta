package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.automation.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.sdk.*
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChatScheduledOutcomeTest {
    @Test fun earlyDenialOutsideLastPageDisablesRecurrence() = longRun(false)
    @Test fun earlyUnknownOutsideLastPageDisablesRecurrence() = longRun(true)

    private fun longRun(unknown: Boolean) = runBlocking {
        val root = Files.createTempDirectory("scheduled-outcome").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fun fixture(toolId: String, risk: ToolRisk, effect: ToolEffect) = object : Tool {
            override val id = toolId
            override val spec = ToolSpec(id, "Fixture", buildJsonObject { put("type", "object") }, risk = risk)
            override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult("ok", effect = effect)
        }
        val first = fixture("first", if (unknown) ToolRisk.READ else ToolRisk.WRITE,
            if (unknown) ToolEffect.UNKNOWN else ToolEffect.NONE)
        val host = HostToolBridgeRoot(budget, first).initialize(
            webTools = listOf(fixture("read", ToolRisk.READ, ToolEffect.NONE)),
            policy = ApprovalPolicy(
                mode = { ApprovalMode.FULL_AUTO },
                denied = { !unknown && it.definition?.toolKey == "host/clock" },
            )
        ) { store }
        val turns = AtomicInteger()
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow {
                val turn = turns.incrementAndGet()
                emit(Events.started("scheduled-$turn", request.model))
                if (turn <= 25) {
                    emit(Events.toolStart(0, "wire-$turn", if (turn == 1) "host_clock" else "host_read"))
                    emit(Events.toolDelta(0, "{\"n\":$turn}")); emit(Events.end(0))
                    emit(Events.finished(FinishReason.TOOL_CALLS))
                } else {
                    emit(Events.text(0, "Done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                }
            }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "test"), ApiKeyCredentials("test"))
        val owner = ChatSessionOwner(scope, { host }, { snapshot }, targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
        val tasks = ScheduledTasks(ScheduledTaskStore(root), object : TaskScheduler {
            override suspend fun enqueue(task: ScheduledTask, token: String, at: Long, trial: Boolean) = Unit
            override suspend fun cancel(id: String) = Unit
            override suspend fun cancelTrial(id: String, token: String) = Unit
        })
        try {
            tasks.initialize(); tasks.save(ScheduledTask(name = "Daily", prompt = "Read", model = ModelRef("p", "m"),
                schedule = TaskSchedule(ScheduleKind.DAILY, "UTC", "09:00")))
            val task = tasks.store.read().tasks.single(); tasks.trial(task.id)
            val token = tasks.store.read().tasks.single().pendingTrial!!
            assertTrue(tasks.claim(task.id, task.revision, token, true) is TaskClaim.Accepted)
            val outcome = withTimeout(10_000) { owner.scheduledRuns.run("Read", ScheduledChatContext(snapshot,
                ChatPromptSnapshot(), ChatTaskPresence.None, testArchive()), { true }, { tasks.bound(task.id, token, it) }) }
            owner.select(requireNotNull(tasks.store.read().tasks.single().sessionId)).join()
            fun unsafe(record: InvocationRecord) = record.state == Status.REJECTED || record.result?.effect == Effect.UNKNOWN
            assertEquals(26, turns.get())
            assertEquals(25, store.records().size)
            assertEquals(1, store.records().count(::unsafe))
            assertEquals(0, owner.state.value.records.values.count(::unsafe))
            assertNotNull(owner.state.value.older)
            assertEquals(ScheduledStatus.ATTENTION, outcome.status)
            assertEquals("Done", outcome.summary)
            val finished = tasks.finish(task.id, token, outcome)!!
            assertFalse(finished.enabled); assertNull(finished.nextAt)
            assertEquals(ScheduledStatus.ATTENTION, finished.status)
            owner.newSession().join()
            assertEquals(ScheduledStatus.ATTENTION, outcome.status)
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close() }
    }
}
