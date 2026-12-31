package io.github.bytejuno.thetacore.memory

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.AgentDatabase
import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import io.github.bytejuno.thetacore.agent.protocol.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class MemoryExtractorTest {
    private fun database() = AgentDatabase.open(Files.createTempDirectory("extractor").resolve(AgentDatabase.FILE_NAME), BundledSQLiteDriver())
    private fun conversation() = listOf(message(Role.USER, textPart("I prefer concise Chinese responses.")),
        message(Role.ASSISTANT, textPart("Understood.")))

    @Test fun mockLlmAddsCursorFiltersSecretsAndContainsErrors() = runBlocking {
        database().use { db ->
            val store = MemoryStore(db)
            val extractor = MemoryExtractor(store, complete = { """{"actions":[{"action":"ADD","content":"偏好简洁中文回复","category":"preferences","importance":4},{"action":"ADD","content":"sk-live-secret"}]}""" })
            val result = extractor.afterAssistantTurn("session", conversation())
            assertEquals(1, result.changed); assertEquals(2, store.extractionCursor("session"))
            assertEquals("偏好简洁中文回复", store.search().single().content)
            val broken = MemoryExtractor(store, complete = { error("offline") }).afterAssistantTurn("another", conversation())
            assertTrue(broken.failed); assertEquals(0, store.extractionCursor("another"))
        }
    }

    @Test fun emptyLearnedProfileDoesNotEraseTheUsersHistoryOrOverwriteANewerEdit() = runBlocking {
        database().use { db ->
            val store = MemoryStore(db)
            val key = "user_profile"
            val first = store.saveBlock(key, "最初的画像")
            val second = store.saveBlock(key, "新的画像")
            assertNull(store.applyLearnedBlock(key, first, "", "session"))
            assertEquals(second, store.getBlock(key))
            val extractor = MemoryExtractor(store, complete = {
                """{"actions":[{"action":"UPSERT_BLOCK","block_key":"user_profile","content":""}]}"""
            })
            assertEquals(1, extractor.afterAssistantTurn("session", conversation()).changed)
            assertEquals("", store.getBlock(key)?.content)
            assertEquals(listOf(second.content, first.content), store.blockHistory(key).map { it.content })
        }
    }

    @Test fun mockLlmUpdatesDeletesAndUpsertsBlocks() = runBlocking {
        database().use { db ->
            val store = MemoryStore(db); val first = store.save("偏好咖啡", "preferences")
            val extractor = MemoryExtractor(store, complete = {
                """{"actions":[{"action":"UPDATE","id":"${first.id}","content":"偏好茶","importance":5},{"action":"UPSERT_BLOCK","block_key":"user_profile","content":"偏好热茶"}]}"""
            })
            val result = extractor.afterAssistantTurn("session", conversation())
            assertEquals(2, result.changed); assertEquals("偏好茶", store.get(first.id)!!.content)
            assertEquals("偏好热茶", store.getBlock("user_profile")!!.content)
        }
        database().use { db ->
            val store = MemoryStore(db); val first = store.save("过期信息")
            val extractor = MemoryExtractor(store, complete = {
                """{"actions":[{"action":"DELETE","id":"${first.id}"}]}"""
            })
            assertEquals(1, extractor.afterAssistantTurn("session", conversation()).changed)
            assertNull(store.get(first.id))
        }
    }

    @Test fun secretPatternsAndInputRedactionPreventPersistingCredentials() = runBlocking {
        for (secret in listOf("sk-test", "AIza123", "ghp_123", "Bearer abc", "-----BEGIN RSA PRIVATE KEY-----",
            "PIN: 1234", "password: test", "密码是1234", "api_key=secret")) assertTrue(secret, MemoryExtractor.containsSecret(secret))
        database().use { db ->
            val store = MemoryStore(db); var supplied = ""
            val extractor = MemoryExtractor(store, complete = { supplied = it; """{"actions":[{"action":"NOOP"}]}""" })
            val messages = listOf(message(Role.USER, textPart("Bearer very-secret-value")), message(Role.ASSISTANT, textPart("Acknowledged")))
            extractor.afterAssistantTurn("redacted", messages)
            assertFalse(supplied.contains("very-secret-value")); assertEquals(2, store.extractionCursor("redacted"))
        }
    }

    @Test fun gatesCursorSingleFlightAndCancellationAreRespected() = runBlocking {
        database().use { db ->
            val store = MemoryStore(db); var calls = 0
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val extractor = MemoryExtractor(store, complete = {
                calls++; entered.complete(Unit); release.await(); """{"actions":[{"action":"NOOP"}]}"""
            })
            store.setAutoExtractEnabled(false)
            extractor.afterAssistantTurn("session", conversation()); assertEquals(0, calls)
            store.setAutoExtractEnabled(true); store.setEnabled(false)
            extractor.afterAssistantTurn("session", conversation()); assertEquals(0, calls)
            store.setEnabled(true)
            extractor.afterAssistantTurn("session", conversation().take(1)); assertEquals(0, calls)
            val first = async { extractor.afterAssistantTurn("session", conversation()) }; entered.await()
            val second = async { extractor.afterAssistantTurn("session", conversation()) }
            release.complete(Unit); first.await(); second.await()
            assertEquals(1, calls); assertEquals(2, store.extractionCursor("session"))
            val cancelled = MemoryExtractor(store, complete = { throw CancellationException("stop") })
            try { cancelled.afterAssistantTurn("cancelled", conversation()); fail("Cancellation swallowed") }
            catch (_: CancellationException) { assertEquals(0, store.extractionCursor("cancelled")) }
        }
    }

    @Test fun invalidResponsesAndDisabledDuringCompletionDoNotAdvanceCursor() = runBlocking {
        database().use { db ->
            val store = MemoryStore(db)
            val malformed = MemoryExtractor(store, complete = { """{"actions":[{"action":"ADD","content":false}]}""" })
            assertTrue(malformed.afterAssistantTurn("invalid", conversation()).failed); assertEquals(0, store.extractionCursor("invalid"))
            val disabled = MemoryExtractor(store, complete = {
                store.setAutoExtractEnabled(false); """{"actions":[{"action":"ADD","content":"new fact"}]}"""
            })
            disabled.afterAssistantTurn("disabled", conversation())
            assertEquals(0, store.usage().count); assertEquals(0, store.extractionCursor("disabled"))
        }
    }

    @Test fun manualRecentExtractionAndOfflineFallbackPreserveDistinctDetails() = runBlocking {
        database().use { db ->
            val store = MemoryStore(db); store.setAutoExtractEnabled(false)
            val extractor = MemoryExtractor(store, complete = { """{"actions":[{"action":"ADD","content":"Likes tea"}]}""" },
                recentSessions = { limit -> assertEquals(5, limit); listOf(MemoryConversation("history", conversation())) })
            assertEquals(1, extractor.extractFromRecentSessions().changed); assertEquals(2, store.extractionCursor("history"))
            store.save("likes tea!", pinned = true, importance = 5)
            store.save("Does not like tea")
            store.save("Expired", expiresAt = 1)
            val offline = MemoryExtractor(store, complete = { error("offline") }).consolidateMemories()
            assertFalse(offline.failed); assertEquals(2, offline.changed); assertEquals(2, store.usage().count)
            assertTrue(store.search().any { it.content == "Does not like tea" })
            assertTrue(store.search().any { it.pinned && it.importance == 5 })
        }
    }

    @Test fun noopAndOfflineConsolidationStayBounded() = runBlocking {
        database().use { db ->
            val store = MemoryStore(db); store.save("Prefers tea."); store.save("prefers tea!")
            val extractor = MemoryExtractor(store, complete = { """{"actions":[{"action":"NOOP"}]}""" })
            assertEquals(0, extractor.afterAssistantTurn("session", conversation()).changed)
            assertEquals(1, extractor.consolidateMemories().changed)
            assertEquals(1, store.usage().count)
        }
    }
}
