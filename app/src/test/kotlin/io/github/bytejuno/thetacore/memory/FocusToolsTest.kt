package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.callBinding
import io.github.bytejuno.thetacore.automation.TaskToolScope
import io.github.bytejuno.thetacore.chat.chatDefinitions
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FocusToolsTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { BriefStore(temp.root) }
    private val reviews = FocusReviews()
    private var allowed = true
    private var schedules = 0
    private val read by lazy { FocusReadTool(store) { allowed } }
    private val update by lazy { FocusUpdateTool(store, reviews, "Review", { allowed }, { schedules++ }) }
    private val original = BriefPolicy(true, setOf(BriefSource.CHAT, BriefSource.WEB), listOf("Rail"),
        "Use bullet points", model = true, budget = 2, start = 9, stop = 17)

    private fun env(background: Boolean = false, respond: suspend (FocusReview) -> JsonObject? = { error("unexpected") }) =
        ToolEnv("run", "session", "call", background, { _, _ -> }, onInput = { prompt, schema ->
            assertEquals("Review", prompt)
            assertFalse(schema.toString().contains("Rail"))
            assertNull(reviews.find("call", "other", "run"))
            assertNull(reviews.find("call", "session", "other"))
            respond(requireNotNull(reviews.find("call", "session", "run")))
        })
    private fun section(key: String) = buildJsonObject { put("section", key) }
    private suspend fun topics(vararg values: String): JsonObject {
        val book = store.read()
        return buildJsonObject {
            put("version", book.revision.toString())
            putJsonArray("topics") { values.forEach { add(it) } }
        }
    }
    private suspend fun preference(value: String): JsonObject {
        val book = store.read()
        return buildJsonObject { put("version", book.revision.toString()); put("preference", value) }
    }

    @Test fun readsReturnOnlyTheSelectedSectionAndItsVersion() = runBlocking {
        store.configure(original)
        store.saveResearch(ResearchNote("private", "Travel", "Diary", "Rail", 1), null) { true }
        val version = store.read().revision.toString()
        val fields = read.call(section("topics"), env())
        assertEquals(ToolEffect.NONE, fields.effect)
        assertEquals(topics("Rail"), Json.parseToJsonElement(fields.text))
        val prefs = read.call(section("preference"), env())
        assertEquals(preference(original.preference), Json.parseToJsonElement(prefs.text))
        assertTrue(fields.text.contains(version))
        assertTrue(read.call(section("sources"), env()).isError)
        assertTrue(read.call(section("topics"), env(true)).isError)
        allowed = false
        assertTrue(read.call(section("preference"), env()).isError)
    }

    @Test fun addingAndRenamingTopicsDoesNotEnableBackgroundWorkOrChangeOtherFields() = runBlocking {
        val disabled = original.copy(enabled = false)
        store.configure(disabled)
        val edited = topics("Rail", "Walking")
        val result = update.call(edited, env {
            assertFalse(it.change.sendsTopics)
            assertFalse(it.change.usesModel)
            assertEquals(disabled, store.read().policy)
            it.confirm()
        })
        assertEquals(ToolEffect.APPLIED, result.effect)
        assertFalse(result.text.contains("Walking"))
        assertTrue(update.call(edited, env()).isError)
        assertEquals(ToolEffect.APPLIED, update.call(topics("Cycling", "Walking"), env { it.confirm() }).effect)
        assertEquals(disabled.copy(topics = listOf("Cycling", "Walking")), BriefStore(temp.root).read().policy)
        assertEquals(0, schedules)
    }

    @Test fun webAndModelDisclosureFollowsTheExistingPolicyAndRemovingLastTopicPausesUpdates() = runBlocking {
        store.configure(original)
        val note = ResearchNote("rail", "Rail", "Private", "Rail", 1)
        store.saveResearch(note, null) { true }
        assertEquals(ToolEffect.APPLIED, update.call(topics("Trains"), env {
            assertTrue(it.change.sendsTopics)
            assertTrue(it.change.usesModel)
            it.confirm()
        }).effect)
        assertEquals(ToolEffect.APPLIED, update.call(topics(), env {
            assertTrue(it.change.pausesUpdates)
            assertFalse(it.change.sendsTopics)
            it.confirm()
        }).effect)
        assertEquals(original.copy(enabled = false, topics = emptyList()), store.read().policy)
        assertEquals(listOf(note), store.read().research)
        assertEquals(1, schedules)
    }

    @Test fun editingAndClearingPreferenceLeavesTopicsIntact() = runBlocking {
        store.configure(original)
        val value = "Use bullet points\n中文优先"
        assertEquals(ToolEffect.APPLIED, update.call(preference(value), env {
            assertFalse(it.change.updatesTopics)
            assertFalse(it.change.sendsTopics)
            assertTrue(it.change.usesModel)
            it.confirm()
        }).effect)
        assertEquals(original.copy(preference = value), store.read().policy)
        assertEquals(ToolEffect.NONE, update.call(preference(value), env()).effect)
        assertEquals(ToolEffect.APPLIED, update.call(preference(""), env { it.confirm() }).effect)
        assertEquals(original.copy(preference = ""), store.read().policy)
    }

    @Test fun cancellationForgedOrReusedReceiptsAndRevokedAccessNeverCommit() = runBlocking {
        store.configure(original)
        val edit = topics("Travel")
        var previous: JsonObject? = null
        assertEquals(ToolEffect.NONE, update.call(edit, env { previous = it.confirm(); null }).effect)
        assertEquals(ToolEffect.NONE, update.call(edit, env { previous }).effect)
        assertEquals(ToolEffect.NONE, update.call(edit, env { buildJsonObject { put("receipt", "fake") } }).effect)
        assertTrue(update.call(edit, env { allowed = false; it.confirm() }).isError)
        assertNull(reviews.find("call", "session", "run"))
        assertEquals(original, store.read().policy)
    }

    @Test fun simultaneousSettingsChangesInvalidateConfirmationAndStaleSettingsCannotOverwrite() = runBlocking {
        store.configure(original)
        val newer = original.copy(model = false)
        assertTrue(update.call(preference("short"), env {
            store.configure(newer)
            it.confirm()
        }).isError)
        assertTrue(runCatching { store.configure(original, expected = original) }.isFailure)
        assertEquals(newer, store.read().policy)
    }

    @Test fun toolRejectsPolicyFieldsDuplicatesSecretsAndOversizedInputBeforeReview() = runBlocking {
        store.configure(original)
        val edit = topics("Travel")
        for (args in listOf(
            JsonObject(edit + ("enabled" to JsonPrimitive(true))),
            JsonObject(edit + ("preference" to JsonPrimitive(""))),
            JsonObject(edit - "version"),
            JsonObject(edit - "topics" + ("sources" to JsonArray(emptyList()))),
            topics("a\nb"), topics(""), topics("a", " A "), topics("x".repeat(61)),
            topics(*Array(13) { "Item $it" }), preference("x".repeat(301)), preference("password=private123"),
        )) assertTrue(args.toString(), update.call(args, env()).isError)
        assertTrue(update.call(edit, env(true)).isError)
        assertEquals(original, store.read().policy)
    }

    @Test fun normalChatNeedsMatchingLiveConfirmationAfterToolApproval() = runBlocking {
        val budget = PluginExecutionBudget()
        val db = openTestStore(temp.newFolder())
        try {
            val host = HostToolBridgeRoot(budget).initialize(
                policy = ApprovalPolicy(mode = { ApprovalMode.STRICT }), memoryTools = { listOf(read, update) },
            ) { db }
            val keys = setOf(FOCUS_READ, FOCUS_UPDATE)
            val definitions = host.chatDefinitions("run", false).filter { it.toolKey in keys }
            assertEquals(2, definitions.size)
            assertTrue(definitions.none { TaskToolScope().allows(it) })
            assertTrue(host.chatDefinitions("story", true).none { it.toolKey in keys })
            assertTrue(host.chatDefinitions("task", false, unattended = true).none { it.toolKey in keys })
            val binding = BindingValue.copyOf(callBinding("test", "focus", null, 0, "wire"))
            val id = binding.callId
            host.prepare(InvocationInput(binding, "chain", "session", "run", "focus", 0,
                topics("Travel").toString(), definitions.single { it.toolKey == FOCUS_UPDATE }, false, Risk.WRITE))
            host.decide(id, requireNotNull(host.ledger.get(id)?.pending).id, Decision.ALLOW_ONCE)
            host.dispatch(id)
            withTimeout(10_000) {
                while (host.activeInputs(listOf(id))[id] == null) delay(10)
                val request = host.activeInputs(listOf(id)).getValue(id)
                assertEquals(BriefPolicy(), store.read().policy)
                val receipt = requireNotNull(reviews.find(id, "session", "run")).confirm()
                assertFalse(host.respondInput("other", id, request.id, receipt))
                assertFalse(host.respondInput("session", id, "expired", receipt))
                assertTrue(host.respondInput("session", id, request.id, receipt))
                assertFalse(host.respondInput("session", id, request.id, receipt))
                host.awaitObservedExit(id)
            }
            assertNull(reviews.find(id, "session", "run"))
            assertEquals(Effect.APPLIED, host.ledger.get(id)?.result?.effect)
            assertEquals(BriefPolicy(topics = listOf("Travel")), store.read().policy)
        } finally { budget.close(); db.close() }
    }
}
