package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.automation.TaskToolScope
import io.github.bytejuno.thetacore.chat.chatDefinitions
import io.github.bytejuno.thetacore.chat.references
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResearchNotesTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { BriefStore(temp.root) }
    private val note = ResearchNote("trip-2026", "Trip options", "Train **times**", "Travel", 18)
    private val env = ToolEnv("run", "session", "call", false, { _, _ -> })
    private var authorized = true
    private val read by lazy { ResearchTool(false, store) { _, key -> authorized && key == RESEARCH_READ } }
    private val write by lazy { ResearchTool(true, store) { _, key -> authorized && key == RESEARCH_WRITE } }
    private fun args(slug: String = note.slug, content: String = note.content, version: String? = null,
        exportToWorkspace: Boolean? = null) =
        buildJsonObject {
            put("slug", slug); put("content", content); put("title", note.title); put("topic_key", note.topic)
            version?.let { put("version", it) }
            exportToWorkspace?.let { put("export_to_workspace", it) }
        }

    @Test fun oldBookReadsAndResearchPersistsWithoutEnablingBackgroundWork() = runBlocking {
        val old = Json.parseToJsonElement(BriefBook().encode()).jsonObject - "research"
        temp.root.resolve("focus-briefings.json").writeText(JsonObject(old).toString())
        assertTrue(store.read().research.isEmpty())
        assertEquals(NoteSave.SAVED, store.saveResearch(note, null) { true })
        val fresh = BriefStore(temp.root).read()
        assertEquals(note, fresh.research.single())
        assertEquals(BriefPolicy(), fresh.policy)
        assertTrue(fresh.visible().isEmpty())
        assertTrue(fresh.encode(export = true).contains(note.content))
        assertEquals(note.markdown(), store.references("TIMES").single().load())
    }

    @Test fun rollingBriefingsKeepResearchButNeverShareItWithAutomaticPromptsOrViceVersa() = runBlocking {
        store.saveResearch(note, null) { true }
        store.configure(BriefPolicy(true, setOf(BriefSource.NOTIFICATION), model = true))
        val start = Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()
        repeat(31) { day ->
            val time = start + day * 86_400_000L
            val generated = store.generate(time, ZoneId.of("UTC"), {
                listOf(BriefSignal(BriefSource.NOTIFICATION, time, "private alert $day"))
            }) { prompt -> assertFalse(prompt.contains(note.content)); "private summary" }
            assertNotNull(generated)
        }
        assertEquals(30, store.read().notes.size)
        assertEquals(note, store.read().research.single())
        val index = read.call(buildJsonObject {}, env)
        assertFalse(index.isError)
        assertTrue(index.text.contains(note.slug))
        assertFalse(index.text.contains("private"))
        assertFalse(index.text.contains("Train"))
        assertTrue(store.read().visible().none { it.reference().contains(note.content) })
    }

    @Test fun updateRequiresExactVersionAndStaleReferenceCannotLoad() = runBlocking {
        val saved = write.call(args(), env)
        assertEquals(ToolEffect.APPLIED, saved.effect)
        val version = store.read().research.single().version
        val choice = store.references("Travel").single()
        assertTrue(write.call(args(content = "new"), env).isError)
        assertEquals(ToolEffect.APPLIED, write.call(args(content = "new", version = version), env).effect)
        assertTrue(write.call(args(content = "stale", version = version), env).isError)
        assertTrue(runCatching { choice.load() }.isFailure)
        assertEquals("new", store.read().research.single().content)
        assertEquals(1, store.read().research.size)
    }

    @Test fun pagedReadPreservesUnicodeAndRefusesMixedVersions() = runBlocking {
        val body = "a".repeat(999) + "📙" + "b".repeat(46_999)
        assertFalse(write.call(args(content = body), env).isError)
        val version = store.read().research.single().version
        suspend fun page(offset: Int) = read.call(buildJsonObject {
            put("slug", note.slug); put("offset", offset); put("version", version); put("max_chars", 1000)
        }, env)
        var offset = 0
        val combined = StringBuilder()
        do {
            val part = Json.parseToJsonElement(page(offset).text).jsonObject
            combined.append(part.getValue("content").jsonPrimitive.content)
            offset = part["next_offset"]?.jsonPrimitive?.int ?: break
            assertFalse(body[offset].isLowSurrogate())
        } while (true)
        assertEquals(body, combined.toString())
        assertFalse(write.call(args(version = version), env).isError)
        assertTrue(page(999).isError)
    }

    @Test fun layoutSplitsLongNotesWithoutBreakingPairsOrDroppingLines() {
        val text = "a".repeat(1023) + "📙" + "\n".repeat(25_000) + "end"
        val pages = note.copy(content = text).displayParts()
        assertTrue(pages.all { it.length <= 1024 && !it.first().isLowSurrogate() })
        assertEquals(text, pages.joinToString(""))
    }

    @Test fun invalidAndDisabledCallsLeaveNoNotes() = runBlocking {
        for (slug in listOf("../x", "with.md", "ABC", "-invalid", "0".repeat(65)))
            assertTrue(write.call(args(slug), env).isError)
        for (body in listOf("", "x".repeat(48_001), "password: placeholder", "123\u0000x"))
            assertTrue(write.call(args(content = body), env).isError)
        assertTrue(write.call(JsonObject(args() + ("export_to_workspace" to JsonPrimitive("true"))), env).isError)
        assertTrue(write.call(args(), ToolEnv("run", "s", "c", true, { _, _ -> })).isError)
        authorized = false
        assertTrue(write.call(args(), env).isError)
        assertTrue(read.call(buildJsonObject {}, env).isError)
        var checks = 0
        assertTrue(ResearchTool(true, store) { _, _ -> ++checks == 1 }.call(args(), env).isError)
        assertTrue(store.read().research.isEmpty())
    }

    @Test fun workspaceExportIsOptInAndNeverOverwritesAnExistingCopy() = runBlocking {
        val workspace = temp.newFolder()
        val writer = ResearchTool(true, store,
            exportToWorkspace = { saved -> saved.exportCopy(workspace) }) { _, key ->
            authorized && key == RESEARCH_WRITE
        }

        val default = writer.call(args(), env)
        assertFalse(default.isError)
        assertFalse(workspace.resolve("briefs/${note.filename}").exists())
        assertFalse(default.text.contains("workspace_exported"))

        val first = writer.call(args(version = store.read().research.single().version, exportToWorkspace = true), env)
        assertFalse(first.isError)
        assertTrue(Json.parseToJsonElement(first.text).jsonObject["workspace_exported"]!!.jsonPrimitive.boolean)
        val copy = workspace.resolve("briefs/${note.filename}")
        assertEquals(note.markdown(), copy.readText())
        val version = store.read().research.single().version

        val update = writer.call(args(content = "Updated research", version = version, exportToWorkspace = true), env)
        assertFalse(update.isError)
        assertFalse(Json.parseToJsonElement(update.text).jsonObject["workspace_exported"]!!.jsonPrimitive.boolean)
        assertEquals(note.markdown(), copy.readText())
        assertEquals("Updated research", store.read().research.single().content)
        assertEquals(listOf(note.filename), copy.parentFile!!.list()!!.toList())
    }

    @Test fun topicAndKeywordDeletionRejectOutdatedSnapshots() = runBlocking {
        store.configure(BriefPolicy(true, setOf(BriefSource.CHAT), listOf("Travel")))
        store.saveResearch(note, null) { true }
        val before = store.read()
        val removal = requireNotNull(before.topicRemoval("TRAVEL"))
        val forget = before.previewForget("times", false)
        assertEquals(note, forget.research.single())
        val changed = note.copy(content = "New times", version = "next")
        store.saveResearch(changed, note.version) { true }
        assertFalse(store.removeResearch(note))
        assertFalse(store.removeTopic(removal))
        assertFalse(store.forgetMatches(forget) { error("stale") })
        assertTrue(store.removeTopic(store.read().topicRemovals().single()))
        assertFalse(store.read().policy.enabled)
        assertTrue(store.read().research.isEmpty())
        store.saveResearch(note, null) { true }
        assertTrue(store.forgetMatches(store.read().previewForget("train", false)) { true })
        assertTrue(store.read().research.isEmpty())
    }

    @Test fun workspaceCopyDoesNotReplaceFilesOrDisappearOnLocalRemoval() = runBlocking {
        val workspace = temp.newFolder()
        store.saveResearch(note, null) { true }
        assertTrue(note.exportCopy(workspace))
        assertFalse(note.copy(content = "other").exportCopy(workspace))
        store.forget()
        assertTrue(store.read().research.isEmpty())
        assertEquals(note.markdown(), workspace.resolve("briefs/trip-2026.md").readText())
    }

    @Test fun noExposureToTasksAndRoleplay() = runBlocking {
        val budget = PluginExecutionBudget()
        val db = openTestStore(temp.newFolder())
        try {
            val host = HostToolBridgeRoot(budget).initialize(
                policy = ApprovalPolicy(mode = { ApprovalMode.STRICT }), memoryTools = { listOf(read, write) },
            ) { db }
            val keys = setOf(RESEARCH_READ, RESEARCH_WRITE)
            val tools = host.chatDefinitions("regular", false).filter { it.toolKey in keys }
            assertEquals(2, tools.size)
            assertTrue(tools.none { TaskToolScope().allows(it) })
            assertTrue(host.chatDefinitions("story", true).none { it.toolKey in keys })
            assertTrue(host.chatDefinitions("task", false, unattended = true).none { it.toolKey in keys })
        } finally { budget.close(); db.close() }
    }
}
