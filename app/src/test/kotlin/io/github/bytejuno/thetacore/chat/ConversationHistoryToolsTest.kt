package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.automation.TaskToolGroup
import io.github.bytejuno.thetacore.automation.TaskToolScope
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

class ConversationHistoryToolsTest {
    private fun env(sessionId: String = "session-current") =
        ToolEnv("run-1", sessionId, "call-1", false, { _, _ -> })

    @Test fun searchAndReadFindPastMessagesRespectGroupsAndNeverBlockActiveWriters() = runBlocking {
        val dir = Files.createTempDirectory("conv-history-tools").toFile()
        try {
            openTestStore(dir).use { store ->
                // Populate three visible sessions + one delegated child session.
                store.createHistory("session-work").use { h ->
                    h.append(h.revision(), listOf(
                        message(Role.USER, textPart("Let's review the Q4 deployment checklist.")),
                        message(Role.ASSISTANT, textPart("Sure! Remember to rotate the staging token before Friday.")),
                        message(Role.USER, textPart("Also check the PostgreSQL connection pool size.")),
                        message(Role.ASSISTANT, textPart("Pool size is currently set to 32 connections.")),
                    ))
                }
                store.createHistory("session-travel").use { h ->
                    h.append(h.revision(), listOf(
                        message(Role.USER, textPart("Plan a 3-day Kyoto itinerary.")),
                        message(Role.ASSISTANT, textPart("Day 1: Fushimi Inari and Gion.")),
                    ))
                }
                store.createHistory("session-current").use { h ->
                    h.append(h.revision(), listOf(
                        message(Role.USER, textPart("What staging token did we discuss earlier?")),
                    ))
                }
                val delegatedId = store.createDelegatedHistory("session-work").use { child ->
                    child.append(child.revision(), listOf(
                        message(Role.USER, textPart("Internal subagent secret staging token note")),
                    ))
                    child.sessionId
                }

                val workGroup = store.sessionMetadata.createGroup("Engineering", "session-work")
                store.sessionMetadata.rename("session-work", "Q4 Release Plan")

                val tools = conversationHistoryTools(store).associateBy { it.id }
                val search = tools.getValue("conversation_search")
                val read = tools.getValue("conversation_read")

                // 1. Blank query lists recent visible sessions, excludes current and delegated.
                val recent = search.call(buildJsonObject {}, env("session-current"))
                assertFalse(recent.isError)
                assertEquals(ToolEffect.NONE, recent.effect)
                val recentIds = (recent.structured as JsonObject).getValue("conversations").jsonArray
                    .map { it.jsonObject.getValue("session_id").jsonPrimitive.content }
                assertTrue("session-work" in recentIds)
                assertTrue("session-travel" in recentIds)
                assertFalse("session-current" in recentIds)
                assertFalse(delegatedId in recentIds)

                // 2. Keyword search finds message content match, excludes delegated and current by default.
                val hit = search.call(buildJsonObject { put("query", "staging token") }, env("session-current"))
                assertFalse(hit.isError)
                val matched = (hit.structured as JsonObject).getValue("conversations").jsonArray
                assertEquals(1, matched.size)
                val item = matched.single().jsonObject
                assertEquals("session-work", item.getValue("session_id").jsonPrimitive.content)
                assertEquals("Q4 Release Plan", item.getValue("title").jsonPrimitive.content)
                assertEquals("Engineering", item.getValue("group_name").jsonPrimitive.content)
                assertEquals("message", item.getValue("match_source").jsonPrimitive.content)
                assertEquals("assistant", item.getValue("match_role").jsonPrimitive.content)
                assertTrue(item.getValue("excerpt").jsonPrimitive.content.contains("staging token"))

                // 3. Group filter works by group name and returns empty for non-matching group.
                val inGroup = search.call(buildJsonObject {
                    put("group", "engineering")
                    put("query", "Kyoto")
                }, env("session-current"))
                assertEquals(0, (inGroup.structured as JsonObject).getValue("count").jsonPrimitive.int)
                val inGroupById = search.call(buildJsonObject {
                    put("group", workGroup.id)
                }, env("session-current"))
                assertEquals(1, (inGroupById.structured as JsonObject).getValue("count").jsonPrimitive.int)

                // 4. conversation_read succeeds even while the target session has an active open writer!
                store.openHistory("session-work").use { _ ->
                    val latest = read.call(buildJsonObject {
                        put("session_id", "session-work")
                        put("limit", 2)
                        put("from_end", true)
                    }, env("session-current"))
                    assertFalse(latest.isError)
                    val latestMsgs = (latest.structured as JsonObject).getValue("messages").jsonArray
                    assertEquals(2, latestMsgs.size)
                    assertTrue(latestMsgs[0].jsonObject.getValue("text").jsonPrimitive.content.contains("PostgreSQL"))
                    assertTrue(latestMsgs[1].jsonObject.getValue("text").jsonPrimitive.content.contains("32 connections"))

                    val earliest = read.call(buildJsonObject {
                        put("session_id", "session-work")
                        put("limit", 1)
                        put("from_end", false)
                    }, env("session-current"))
                    assertFalse(earliest.isError)
                    val firstMsg = (earliest.structured as JsonObject).getValue("messages").jsonArray.single().jsonObject
                    assertEquals(0L, firstMsg.getValue("index").jsonPrimitive.long)
                    assertTrue(firstMsg.getValue("text").jsonPrimitive.content.contains("Q4 deployment"))

                    val around = read.call(buildJsonObject {
                        put("session_id", "session-work")
                        put("query", "staging token")
                    }, env("session-current"))
                    assertFalse(around.isError)
                    assertEquals(1L, (around.structured as JsonObject).getValue("matched_index").jsonPrimitive.long)
                }

                // 5. Delegated and nonexistent sessions are rejected cleanly.
                val blocked = read.call(buildJsonObject { put("session_id", delegatedId) }, env("session-current"))
                assertTrue(blocked.isError)
                assertEquals(ToolEffect.NONE, blocked.effect)
                val missing = read.call(buildJsonObject { put("session_id", "does-not-exist") }, env("session-current"))
                assertTrue(missing.isError)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun queryWindowCountsReadableMessagesAndBoundsTrimmedMultipartText() = runBlocking {
        val dir = Files.createTempDirectory("conv-history-window").toFile()
        try {
            openTestStore(dir).use { store ->
                val prefix = "x".repeat(491)
                store.createHistory("window").use { h ->
                    h.append(0, listOf(
                        message(Role.USER, textPart("old")),
                        message(Role.ASSISTANT, textPart(" before ")),
                        message(Role.USER, textPart(" \t\n")),
                        message(Role.ASSISTANT, reasoningPart("private", null), textPart("  Hit  "),
                            textPart("\u2003"), textPart("\t$prefix🙂" + "z".repeat(80_000))),
                        message(Role.USER, textPart("after")),
                    ))
                }
                val read = ConversationReadTool(store)
                suspend fun window(chars: Int) = read.call(buildJsonObject {
                    put("session_id", "window")
                    put("query", "hit")
                    put("limit", 3)
                    put("max_chars", chars)
                }, env()).structured!!.jsonObject
                val result = window(503)
                assertEquals(3L, result.getValue("matched_index").jsonPrimitive.long)
                assertTrue(result.getValue("truncated").jsonPrimitive.boolean)
                val messages = result.getValue("messages").jsonArray.map { it.jsonObject }
                assertEquals(listOf(1, 3, 4), messages.map { it.getValue("index").jsonPrimitive.int })
                // One unit remains after the emoji-safe cut: only the ellipsis fits.
                assertEquals(listOf("before", "Hit\n$prefix…", "…"),
                    messages.map { it.getValue("text").jsonPrimitive.content })
                assertEquals(503, messages.sumOf { it.getValue("text").jsonPrimitive.content.length })
                val large = window(12_000).getValue("messages").jsonArray
                assertEquals("Hit\n$prefix🙂" + "z".repeat(3502) + "…",
                    large[1].jsonObject.getValue("text").jsonPrimitive.content)
                assertEquals("after", large[2].jsonObject.getValue("text").jsonPrimitive.content)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun storyModeHidesConversationHistoryAndTaskScopeMapsToMemoryRead() = runBlocking {
        val dir = Files.createTempDirectory("conv-history-scope").toFile()
        val budget = PluginExecutionBudget()
        try {
            openTestStore(dir).use { store ->
                val host = HostToolBridgeRoot(budget).initialize(
                    conversationTools = { conversationHistoryTools(it) },
                ) { store }
                val normalKeys = host.chatDefinitions("run-normal", story = false).map { it.toolKey }.toSet()
                assertTrue(CONVERSATION_SEARCH_TOOL_KEY in normalKeys)
                assertTrue(CONVERSATION_READ_TOOL_KEY in normalKeys)
                assertTrue(AGENT_PLAN_KEY in normalKeys)
                assertTrue(PLAN_RECALL_KEY in normalKeys)
                assertFalse(host.chatDefinitions("unattended-plan", false, unattended = true).any {
                    it.toolKey == AGENT_PLAN_KEY || it.toolKey == PLAN_RECALL_KEY
                })
                val recall = PlanRecallTool(host.ledger)
                assertTrue(recall.call(JsonObject(emptyMap()), env("forged")).isError)

                val storyKeys = host.chatDefinitions("run-story", story = true).map { it.toolKey }.toSet()
                assertFalse(CONVERSATION_SEARCH_TOOL_KEY in storyKeys)
                assertFalse(CONVERSATION_READ_TOOL_KEY in storyKeys)
                assertFalse(AGENT_PLAN_KEY in storyKeys)
                assertFalse(PLAN_RECALL_KEY in storyKeys)

                val memScopeKeys = host.chatDefinitions(
                    "run-mem-scope",
                    story = false,
                    taskScope = TaskToolScope(setOf(TaskToolGroup.MEMORY_READ)),
                ).map { it.toolKey }.toSet()
                assertTrue(CONVERSATION_SEARCH_TOOL_KEY in memScopeKeys)
                assertTrue(CONVERSATION_READ_TOOL_KEY in memScopeKeys)

                val webOnlyKeys = host.chatDefinitions(
                    "run-web-scope",
                    story = false,
                    taskScope = TaskToolScope.WEB_ONLY,
                ).map { it.toolKey }.toSet()
                assertFalse(CONVERSATION_SEARCH_TOOL_KEY in webOnlyKeys)
                assertFalse(CONVERSATION_READ_TOOL_KEY in webOnlyKeys)

                assertEquals(R.string.chat_builtin_conversation_search, builtinTitleForKey(CONVERSATION_SEARCH_TOOL_KEY))
                assertEquals(R.string.chat_builtin_conversation_read, builtinTitleForKey(CONVERSATION_READ_TOOL_KEY))
            }
        } finally {
            budget.close()
            dir.deleteRecursively()
        }
    }
}
