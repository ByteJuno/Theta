package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.plugin.HostToolBridgeRoot
import io.github.bytejuno.thetacore.plugin.PluginExecutionBudget
import io.github.bytejuno.thetacore.plugin.openTestStore
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class CharacterMemoryToolsTest {
    @Test fun scopeIsBoundToStoryAndApprovalCannotOverwriteANewerRevision() = runBlocking {
        val dir = Files.createTempDirectory("role-tools").toFile()
        openTestStore(dir).use { store ->
            val library = store.sessionMetadata.characters
            val card = requireNotNull(library.save(null, CharacterCard("River")))
            val other = requireNotNull(library.save(null, card.card))
            for (session in listOf("first", "second", "twin", "ordinary")) store.createHistory(session).close()
            val story = library.bindNew("first", card)
            library.bindNew("second", card)
            library.bindNew("twin", other)
            val get = CharacterMemoryTool(library, false)
            val write = CharacterMemoryTool(library, true)
            fun env(id: String, unattended: Boolean = false) = ToolEnv("run", id, "call", unattended, { _, _ -> })
            val empty = buildJsonObject {}
            assertTrue(get.call(empty, env("first")).isError)
            val initial = requireNotNull(library.memory(card.id))
            val saved = requireNotNull(library.saveMemory(initial, true, "Harbor\nLighthouse"))
            val details = get.call(buildJsonObject { put("query", "light") }, env("second")).structured.toString()
            assertTrue(details.contains("Lighthouse"))
            assertFalse(details.contains("Harbor"))
            assertFalse(story.characterSystem(emptyList(), null).contains("Lighthouse"))
            assertTrue(story.characterSystem(emptyList(), null, shared = saved.content).contains("Lighthouse"))
            assertTrue(get.call(buildJsonObject { put("character_id", card.id) }, env("first")).isError)
            val args = buildJsonObject { put("revision", saved.revision); put("mode", "append"); put("content", "Guide") }
            for (blocked in listOf(env("twin"), env("ordinary"), env("first", true))) {
                assertTrue(get.call(empty, blocked).isError)
                assertTrue(write.call(args, blocked).isError)
            }
            assertEquals(ToolEffect.APPLIED, write.call(args, env("second")).effect)
            assertEquals(ToolEffect.NONE, write.call(args, env("first")).effect)
            assertEquals("Harbor\nLighthouse\nGuide", library.memory(card.id)?.content)
            assertTrue(library.delete(card))
            assertTrue(get.call(empty, env("first")).isError)
            assertFalse(library.memory(other.id)!!.enabled)
        }
    }

    @Test fun boundedSearchResumesWithinLongLinesAndPreservesUnicode() = runBlocking {
        openTestStore(Files.createTempDirectory("story-page").toFile()).use { store ->
            val library = store.sessionMetadata.characters
            val card = requireNotNull(library.save(null, CharacterCard("River")))
            store.createHistory("story").close()
            library.bindNew("story", card)
            val text = "Dock\n江🌊a\n\nHarbor\n江🌙\n"
            val memory = requireNotNull(library.saveMemory(requireNotNull(library.memory(card.id)), true, text))
            val env = ToolEnv("run", "story", "call", false, { _, _ -> })
            val get = CharacterMemoryTool(library, false)
            suspend fun page(args: JsonObject): JsonObject {
                val result = get.call(args, env)
                assertFalse(result.isError)
                return Json.parseToJsonElement(result.structured.toString()).jsonObject
            }
            for (query in listOf("", "江", "DOCK")) {
                for (size in 1..8) {
                    var line = 1
                    var offset = 0
                    val seen = linkedMapOf<Int, String>()
                    var pages = 0
                    while (true) {
                        assertTrue(++pages <= text.length)
                        val result = page(buildJsonObject {
                            put("revision", memory.revision)
                            put("query", query)
                            put("max_chars", size)
                            put("start_line", line)
                            put("start_offset", offset)
                        })
                        val rows = result.getValue("lines").jsonArray.map { it.jsonObject }
                        assertEquals(JsonPrimitive(rows.size), result["matched_lines"])
                        assertEquals(JsonPrimitive(6), result["line_count"])
                        assertEquals(JsonPrimitive(text.toByteArray().size), result["bytes"])
                        assertEquals(rows.first()["line"], result["start_line"])
                        assertEquals(rows.last()["line"], result["end_line"])
                        var budget = size - (rows.size - 1)
                        for (row in rows) {
                            val n = row.getValue("line").jsonPrimitive.int
                            val value = row.getValue("text").jsonPrimitive.content
                            assertEquals(value, value.toByteArray().toString(Charsets.UTF_8))
                            budget -= value.codePointCount(0, value.length)
                            seen[n] = seen[n].orEmpty() + value
                        }
                        assertTrue(budget >= 0)
                        if (!result.getValue("has_more").jsonPrimitive.boolean) {
                            assertFalse(result.containsKey("next_line"))
                            break
                        }
                        val next = result.getValue("next_line").jsonPrimitive.int
                        val nextOffset = result.getValue("next_offset").jsonPrimitive.int
                        assertTrue(next > line || next == line && nextOffset > offset)
                        line = next
                        offset = nextOffset
                    }
                    assertEquals(memory.linesMatching(query), seen.toList())
                }
            }
            val legacy = page(buildJsonObject {})
            assertEquals(JsonPrimitive(false), legacy["has_more"])
            assertEquals(6, legacy.getValue("lines").jsonArray.size)
            val pastEnd = page(buildJsonObject { put("start_line", 7) })
            assertEquals(JsonNull, pastEnd["start_line"])
            assertEquals(JsonPrimitive(false), pastEnd["has_more"])
            assertEquals(JsonPrimitive(0), pastEnd["matched_lines"])
            for (args in listOf(
                """{"start_line":0}""", """{"start_line":301}""", """{"start_offset":-1}""",
                """{"start_offset":4}""", """{"query":"江","start_offset":1}""",
                """{"max_chars":0}""", """{"max_chars":32001}""", """{"max_chars":"1"}""",
                """{"start_line":4294967297}""", """{"start_line":2,"start_offset":3}"""
            )) assertTrue(args, get.call(Json.parseToJsonElement(args).jsonObject, env).isError)
            requireNotNull(library.saveMemory(memory, true, "Changed"))
            assertTrue(get.call(buildJsonObject { put("revision", memory.revision) }, env).isError)
        }
    }

    @Test fun clearOnlyChangesThisCardAndRejectsStaleOrRevokedApprovals() = runBlocking {
        openTestStore(Files.createTempDirectory("story-clear").toFile()).use { store ->
            val library = store.sessionMetadata.characters
            val card = requireNotNull(library.save(null, CharacterCard("River")))
            val other = requireNotNull(library.save(null, card.card))
            for (session in listOf("one", "two", "other")) store.createHistory(session).close()
            library.bindNew("one", card)
            library.bindNew("two", card)
            library.bindNew("other", other)
            val original = requireNotNull(library.saveMemory(requireNotNull(library.memory(card.id)), true, "River"))
            val twin = requireNotNull(library.saveMemory(requireNotNull(library.memory(other.id)), true, "Other"))
            val get = CharacterMemoryTool(library, false)
            val write = CharacterMemoryTool(library, true)
            fun env(session: String, unattended: Boolean = false) = ToolEnv("run", session, "call", unattended, { _, _ -> })
            fun clear(revision: Long) = buildJsonObject { put("mode", "clear"); put("revision", revision) }
            val request = clear(original.revision)
            assertTrue(clearsStoryMemory(request.toString()))
            assertFalse(clearsStoryMemory("""{"mode":"append","content":"clear"}"""))
            assertFalse(clearsStoryMemory("invalid"))
            assertTrue(write.call(request, env("one", true)).isError)
            for (bad in listOf(
                request + ("content" to JsonPrimitive("not empty")),
                request + ("start_line" to JsonPrimitive(1)),
                request + ("end_line" to JsonPrimitive(1)),
                request + ("character_id" to JsonPrimitive(other.id)),
                request + ("mode" to JsonPrimitive("append")),
                request + mapOf("mode" to JsonPrimitive("replace_range"), "start_line" to JsonPrimitive(1),
                    "end_line" to JsonPrimitive(1))
            )) assertTrue(write.call(JsonObject(bad), env("one")).isError)
            assertEquals(original, library.memory(card.id))
            val edited = requireNotNull(library.saveMemory(original, true, "changed"))
            assertTrue(write.call(request, env("one")).isError)
            assertEquals(edited, library.memory(card.id))
            val cleared = write.call(clear(edited.revision), env("one"))
            assertEquals(ToolEffect.APPLIED, cleared.effect)
            val current = requireNotNull(library.memory(card.id))
            assertTrue(current.enabled)
            assertEquals("", current.content)
            assertEquals(edited.revision + 1, current.revision)
            val read = get.call(buildJsonObject {}, env("two"))
            val empty = Json.parseToJsonElement(read.structured.toString()).jsonObject
            assertEquals(JsonPrimitive(0), empty["line_count"])
            assertTrue(empty.getValue("lines").jsonArray.isEmpty())
            assertEquals(twin, library.memory(other.id))
            val disabled = requireNotNull(library.saveMemory(current, false, "private"))
            assertTrue(write.call(clear(disabled.revision), env("two")).isError)
            assertTrue(get.call(buildJsonObject {}, env("one")).isError)
            assertEquals(disabled, library.memory(card.id))
        }
    }

    @Test fun onlyInteractiveOptedInStoriesHaveCharacterMemoryTools() = runBlocking {
        val dir = Files.createTempDirectory("role-catalog").toFile()
        val budget = PluginExecutionBudget()
        try {
            openTestStore(dir).use { store ->
                val library = store.sessionMetadata.characters
                val host = HostToolBridgeRoot(budget).initialize(memoryTools = {
                    listOf(CharacterMemoryTool(library, false), CharacterMemoryTool(library, true))
                }) { store }
                fun keys(run: String, story: Boolean, enabled: Boolean, background: Boolean = false) =
                    host.chatDefinitions(run, story, unattended = background, sharedMemory = enabled)
                        .map { it.toolKey }.filter { it == STORY_GET || it == STORY_WRITE }.toSet()
                assertTrue(keys("user", false, true).isEmpty())
                assertTrue(keys("off", true, false).isEmpty())
                assertTrue(keys("task", true, true, true).isEmpty())
                assertEquals(setOf(STORY_GET, STORY_WRITE), keys("story", true, true))
            }
        } finally {
            budget.close()
        }
    }
}
