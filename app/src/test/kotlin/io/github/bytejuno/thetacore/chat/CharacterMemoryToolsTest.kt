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
