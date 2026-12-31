package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.chatDefinitions
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstalledSkillSearchTest {
    @get:Rule val directory = TemporaryFolder()
    private val reader = RunSkillReader { _, _, _ -> throw AssertionError("No document reads") }
    private fun env(run: String = "run", unattended: Boolean = false) =
        ToolEnv(run, "session", "call", unattended, { _, _ -> })
    private fun args(query: String? = null, after: String? = null) = buildJsonObject {
        query?.let { put("query", it) }
        after?.let { put("after", it) }
    }
    private suspend fun InstalledSkillSearch.page(query: String? = null, after: String? = null): JsonObject {
        val result = call(args(query, after), env())
        assertFalse(result.text, result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
        return Json.parseToJsonElement(result.text).jsonObject.also { assertEquals(it, result.structured) }
    }
    private fun JsonObject.ids() = getValue("skills").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }

    @Test fun findsOmittedMetadataWithoutOpeningBodiesOrPersonas() = runBlocking {
        val catalog = PluginDataCatalog(directory.newFolder(), 1)
        val files = (100..149).associate { n ->
            "skills/s$n/SKILL.md" to "---\nname: Assistant $n\ndescription: ${"读".repeat(216)} 技能$n\n---\nPRIVATE_BODY"
        } + mapOf("skills/s149/references/guide.md" to "PRIVATE_DOC",
            "personas/guide.json" to """{"id":"guide","name":"Guide","systemPrompt":"PRIVATE_PERSONA"}""")
        val selection = installPromptBundle(catalog, files)
        val data = catalog.promptData(selection)
        assertEquals(50, data.skills.size)
        val prompt = data.system(null, null, "host_skill_read")!!
        assertTrue(prompt.contains("omitted"))
        assertFalse(prompt.contains("s149"))
        reader.bind("run", data)
        val tool = InstalledSkillSearch(reader) { setOf(selection) }
        for (q in listOf("  assistant 149  ", "S149", "技能149")) {
            val page = tool.page(q)
            assertEquals(listOf("test.prompts/s149"), page.ids())
            assertEquals(setOf("id", "name", "description"), page.getValue("skills").jsonArray.single().jsonObject.keys)
            assertFalse(page.toString().contains("PRIVATE_"))
            assertNull(page["nextAfter"])
        }
        assertTrue(tool.page("PRIVATE_BODY").ids().isEmpty())
    }

    @Test fun pagingIsStableAcrossRemovalAndDoesNotAdoptNewPackages() = runBlocking {
        val catalog = PluginDataCatalog(directory.newFolder(), 1)
        fun add(id: String, version: Int = 1) = installPromptBundle(catalog,
            (1..4).associate { "skills/s$it/SKILL.md" to "# Document $it" }, id, version)
        val a = add("pkg.first")
        val b = add("pkg.middle")
        val c = add("pkg.third")
        val data = listOf(c, a, b).map { catalog.promptData(it) }
        reader.bind("run", PluginPromptData(data.flatMap { it.skills }.reversed(),
            selections = data.flatMap { it.selections.entries }.associate { it.toPair() }))
        var enabled = setOf(a, b, c)
        val tool = InstalledSkillSearch(reader) { enabled }
        val first = tool.page()
        assertEquals(6, first.ids().size)
        val cursor = first.getValue("nextAfter").jsonPrimitive.content
        assertEquals("pkg.middle/s2", cursor)
        val second = tool.page(after = cursor)
        assertEquals(data.flatMap { it.skills }.map { it.id }.sorted(), first.ids() + second.ids())
        assertNull(second["nextAfter"])
        enabled = setOf(c, add("pkg.middle", 2), add("pkg.new"))
        assertEquals(data.first().skills.map { it.id }, tool.page(after = cursor).ids())
        assertEquals(data.first().skills.map { it.id }, tool.page().ids())
        enabled = emptySet()
        assertTrue(tool.page().ids().isEmpty())
    }

    @Test fun unavailableScopesAndMalformedArgumentsNeverFallBackToTheWholeInventory() = runBlocking {
        val catalog = PluginDataCatalog(directory.newFolder(), 1)
        val selection = installPromptBundle(catalog, mapOf("skills/find/SKILL.md" to "# Private"))
        val data = catalog.promptData(selection)
        reader.bind("run", data)
        val tool = InstalledSkillSearch(reader) { setOf(selection) }
        for (request in listOf(args(" "), args("x".repeat(101)), args(after = "../path"),
            buildJsonObject { put("query", 3) }, buildJsonObject { put("all", true) })) {
            val failed = tool.call(request, env())
            assertTrue(failed.isError)
            assertFalse(failed.text.contains("Private"))
            assertEquals(ToolEffect.NONE, failed.effect)
        }
        assertTrue(tool.call(args(), env(unattended = true)).isError)
        assertTrue(tool.call(args(), env("other")).isError)
        val changed = data.copy(skills = data.skills.map { it.copy(description = "new") })
        assertThrows(IllegalStateException::class.java) { reader.bind("run", changed) }
        reader.release("run")
        assertTrue(tool.call(args(), env()).isError)
    }

    @Test fun cancellationFromInventoryCheckIsPropagated() = runBlocking {
        reader.bind("run", PluginPromptData())
        val tool = InstalledSkillSearch(reader) { throw CancellationException("stop") }
        try { tool.call(args(), env()); fail() }
        catch (cancelled: CancellationException) { assertEquals("stop", cancelled.message) }
    }

    @Test fun ordinaryChatProjectsAReadToolAndLedgerChecksCurrentActivation() = runBlocking {
        val root = directory.newFolder()
        val catalog = PluginDataCatalog(root, 1)
        val selection = installPromptBundle(catalog, mapOf("skills/find/SKILL.md" to "# Find\n\nLocal files"))
        var enabled = setOf(selection)
        val budget = PluginExecutionBudget()
        try {
            openTestStore(root.resolve("agent").apply { mkdirs() }).use { store ->
                val service = HostToolBridgeRoot(budget).initialize(
                    skillReader = { _, _, _ -> throw AssertionError("No reads") },
                    activeSkillPackages = { enabled },
                ) { store }
                assertFalse(service.chatDefinitions("story", true).any { it.toolKey == INSTALLED_SKILLS })
                assertFalse(service.chatDefinitions("task", false, unattended = true).any { it.toolKey == INSTALLED_SKILLS })
                service.bindSkills("run", catalog.promptData(selection))
                val tool = service.chatDefinitions("run", false).single { it.toolKey == INSTALLED_SKILLS }
                assertEquals(Source.FIRST_PARTY, tool.source)
                assertEquals(Risk.READ, tool.declaredRisk)
                suspend fun search(id: String): InvocationRecord {
                    val calls = ModelEventReducer("test", id).apply {
                        listOf(Events.started("r", "model"), Events.toolStart(0, "wire-$id", tool.modelName),
                            Events.toolDelta(0, """{"query":"find"}"""), Events.end(0),
                            Events.finished(FinishReason.TOOL_CALLS)).forEach(::accept)
                    }
                    val response = service.executeStep(calls, "chain", "session", "run", id)!!
                    return service.ledger.get((response.parts.single() as ContentPart.ToolResult).callId)!!
                }
                val first = search("step1")
                assertEquals(Status.SUCCEEDED, first.state)
                assertEquals(Effect.NONE, first.result!!.effect)
                assertTrue(first.result!!.text.contains("test.prompts/find"))
                enabled = emptySet()
                val revoked = search("step2")
                assertEquals(Status.SUCCEEDED, revoked.state)
                assertFalse(revoked.result!!.text.contains("test.prompts/find"))
            }
        } finally { budget.close() }
    }
}
