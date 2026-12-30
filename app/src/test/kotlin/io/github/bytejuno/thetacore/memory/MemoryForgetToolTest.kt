package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.callBinding
import io.github.bytejuno.thetacore.automation.TaskToolScope
import io.github.bytejuno.thetacore.chat.chatDefinitions
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MemoryForgetToolTest {
    private val query = buildJsonObject { put("query", "orchard") }

    private class Fixture : AutoCloseable {
        val dir = Files.createTempDirectory("forget-review").toFile()
        val store = openTestStore(dir)
        val memories = store.memories
        val briefs = BriefStore(dir)
        val notices = MemoryNotices()
        var schedules = 0
        val records = RelatedRecords(memories, briefs, notices) { schedules++ }
        val reviews = ForgetReviews()
        var allowed = true
        val tool = MemoryForgetTool(records, reviews, "Review") { allowed }
        fun env(unattended: Boolean = false, reply: suspend (ForgetReview) -> JsonObject? = { null }) =
            ToolEnv("run", "session", "call", unattended, { _, _ -> }, onInput = { prompt, schema ->
                assertEquals("Review", prompt)
                assertFalse(schema.toString().contains("orchard"))
                assertNull(reviews.find("call", "other", "run"))
                assertNull(reviews.find("call", "session", "other"))
                reply(requireNotNull(reviews.find("call", "session", "run")))
            })
        override fun close() { store.close() }
    }

    private fun checkReview(block: suspend Fixture.() -> Unit) = runBlocking {
        Fixture().use { f ->
            f.memories.save("orchard project")
            f.memories.saveBlock("preferences", "orchard updates")
            f.briefs.configure(BriefPolicy(topics = listOf("orchard plans", "garden"), preference = "orchard summaries"))
            f.block()
            assertNull(f.reviews.find("call", "session", "run"))
        }
    }

    @Test fun defaultScopeTouchesOnlyReviewedRecordsAndReturnsNoPrivateText() = checkReview {
        assertEquals(ToolRisk.WRITE, tool.spec.risk)
        val result = tool.call(query, env { review ->
            assertNull(review.preview(false).briefs.preference)
            assertTrue(review.preview(false).memory.blocks.isEmpty())
            assertEquals("orchard project", review.preview(false).memory.entries.single().content)
            review.confirm(false)
        })
        assertEquals(ToolEffect.APPLIED, result.effect)
        assertFalse(result.toString().contains("orchard"))
        assertEquals(0, memories.usage().count)
        assertTrue(memories.suppresses("orchard project"))
        assertEquals(1, memories.previewForget("orchard", true).blocks.size)
        assertEquals("orchard summaries", briefs.read().policy.preference)
        assertEquals(listOf("garden"), briefs.read().policy.topics)
        assertEquals(1, schedules)
    }

    @Test fun onlyAnExplicitPreferenceChoiceRemovesBothPreferenceSources() = checkReview {
        val result = tool.call(query, env { review ->
            assertEquals(1, review.preview(true).memory.blocks.size)
            assertEquals("orchard summaries", review.preview(true).briefs.preference)
            review.confirm(true)
        })
        assertEquals(ToolEffect.APPLIED, result.effect)
        assertTrue(memories.previewForget("orchard", true).blocks.isEmpty())
        assertTrue(briefs.read().policy.preference.isEmpty())
        assertTrue(memories.suppresses("orchard summaries"))
    }

    @Test fun cancellationInventedAnswersAndReceiptsFromAnotherRequestDoNothing() = checkReview {
        var stale: JsonObject? = null
        assertEquals(ToolEffect.NONE, tool.call(query, env { stale = it.confirm(true); null }).effect)
        assertEquals(ToolEffect.NONE, tool.call(query, env { stale }).effect)
        assertEquals(ToolEffect.NONE, tool.call(query, env { buildJsonObject { put("receipt", "yes") } }).effect)
        assertEquals(1, memories.usage().count)
        assertEquals(0, schedules)
    }

    @Test fun cancelledWaitReleasesTheReviewWithoutWriting() = checkReview {
        coroutineScope {
            val entered = CompletableDeferred<Unit>()
            val wait = launch { tool.call(query, env { entered.complete(Unit); awaitCancellation() }) }
            withTimeout(5_000) { entered.await() }
            wait.cancelAndJoin()
        }
        assertEquals(1, memories.usage().count)
    }

    @Test fun staleOrRevokedReviewCannotRemoveEitherStore() = checkReview {
        assertEquals(ToolEffect.NONE, tool.call(query, env { memories.save("new orchard"); it.confirm(false) }).effect)
        assertEquals(ToolEffect.NONE, tool.call(query, env {
            briefs.configure(BriefPolicy(topics = listOf("orchard revised")))
            it.confirm(false)
        }).effect)
        assertEquals(ToolEffect.NONE, tool.call(query, env { memories.setEnabled(false); it.confirm(false) }).effect)
        memories.setEnabled(true)
        assertEquals(ToolEffect.NONE, tool.call(query, env { allowed = false; it.confirm(true) }).effect)
        assertEquals(2, memories.usage().count)
        assertEquals(listOf("orchard revised"), briefs.read().policy.topics)
        assertFalse(memories.suppresses("orchard"))
        assertEquals(0, schedules)
    }

    @Test fun modelCannotSelectPreferencesOrBypassInteractiveScope() = checkReview {
        var reached = false
        val unauthorized = env { reached = true; it.confirm(true) }
        for (args in listOf("""{"query":"orchard","preferences":true}""", """{"query":true}""",
                """{"query":" " }""", """{"query":"orchard","confirmed":true}""")) {
            assertTrue(tool.call(Json.parseToJsonElement(args).jsonObject, unauthorized).isError)
        }
        assertTrue(tool.call(query, env(unattended = true)).isError)
        allowed = false
        assertTrue(tool.call(query, unauthorized).isError)
        assertFalse(reached)
        assertEquals(1, memories.usage().count)
    }

    @Test fun chatCatalogAndLedgerRequireIndependentLiveInputEvenAfterWriteApproval() = checkReview {
        val budget = PluginExecutionBudget()
        try {
            val host = HostToolBridgeRoot(budget).initialize(
                policy = ApprovalPolicy(mode = { ApprovalMode.STRICT }), memoryTools = { listOf(tool) },
            ) { store }
            val definition = host.chatDefinitions("run", false).single { it.toolKey == MEMORY_FORGET_KEY }
            assertFalse(TaskToolScope().allows(definition))
            assertTrue(host.chatDefinitions("story", true).none { it.toolKey == MEMORY_FORGET_KEY })
            assertTrue(host.chatDefinitions("task", false, unattended = true).none { it.toolKey == MEMORY_FORGET_KEY })
            val binding = BindingValue.copyOf(callBinding("test", "review", null, 0, "wire"))
            val id = binding.callId
            host.prepare(InvocationInput(binding, "chain", "session", "run", "review", 0,
                query.toString(), definition, false, Risk.WRITE))
            host.decide(id, requireNotNull(host.ledger.get(id)?.pending).id, Decision.ALLOW_ONCE)
            host.dispatch(id)
            withTimeout(10_000) {
                while (host.activeInputs(listOf(id))[id] == null) delay(10)
                val request = host.activeInputs(listOf(id)).getValue(id)
                assertEquals(1, memories.usage().count)
                val receipt = requireNotNull(reviews.find(id, "session", "run")).confirm(false)
                assertFalse(host.respondInput("other", id, request.id, receipt))
                assertFalse(host.respondInput("session", id, "expired", receipt))
                assertTrue(host.respondInput("session", id, request.id, receipt))
                assertFalse(host.respondInput("session", id, request.id, receipt))
                host.awaitObservedExit(id)
            }
            assertEquals(Effect.APPLIED, host.ledger.get(id)?.result?.effect)
            assertNull(reviews.find(id, "session", "run"))
            assertEquals(0, memories.usage().count)
        } finally { budget.close() }
    }
}
