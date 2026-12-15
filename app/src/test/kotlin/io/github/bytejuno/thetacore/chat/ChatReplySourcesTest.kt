package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.markdown.MarkdownParser
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class ChatReplySourcesTest {
    private fun record(key: String, payload: String, session: String = "s", owner: String = "host",
        status: Status = Status.SUCCEEDED, archived: Boolean = false): InvocationRecord {
        val id = UUID.randomUUID().toString()
        val definition = FrozenDefinition("host/$key", key, key, "Test", "{}", Risk.READ, Source.FIRST_PARTY,
            owner, "1", 1, true, null, false, null)
        val input = InvocationInput(BindingValue("openai", "request", null, 0, "wire-$id", id), "chain", session,
            "run", "step", 0, "{}", definition, false, Risk.READ)
        val output = if (archived) StoredToolOutput(io.github.bytejuno.thetacore.agent.ledger.BlobRef(
            "a".repeat(64), "application/json", 35_000), emptyList()) else null
        return InvocationRecord(2, 1, input, definition.digest, status, Risk.READ, "{}", null, emptyList(), null,
            LogicalResult(status, Effect.NONE, "[structured JSON]\n$payload", false, output), emptyList(), null, false, false)
    }
    private fun call(record: InvocationRecord) = message(Role.ASSISTANT, toolCallPart(
        callBinding("openai", "request", null, 0, null, record.callId), record.input.modelName, "{}"))
    private val fetch = """{"url":"https://example.org/news","title":"Read page","links":[{"url":"https://other.org/"}]}"""
    private val search = """{"results":[{"url":"https://example.org/news","title":"News","snippet":"Reports"},
        {"url":"https://docs.example.org/manual","title":"Guide","snippet":"Quick start"},
        {"url":"javascript:alert(1)"},{"url":"https://a:b@example.org/"}]}"""

    @Test fun markdownIncludesTablesQuotesAndFormattingButNotImagesCodeOrUnsafeSchemes() {
        val result = MarkdownParser.parse("""
            > [Official **manual**](https://example.org/news)

            | Guides |
            |---|
            |[Details](https://example.org/guide?id=3#intro)|

            - [Repeated](https://example.org/news)
            - ![Photo](https://example.org/image.png)
            - [Ignore](file:///private.txt)
            - [Invalid](https://example.org:99999/)
            - `[Code](https://example.org/code)`
        """.trimIndent()).replyLinks()
        assertEquals(listOf("Official manual", "Details"), result.map { it.title })
        assertEquals("https://example.org/guide?id=3#intro", result.last().url)
    }

    @Test fun answerLinksMergeEvidenceWithoutCallingSearchResultsReadPages() = runBlocking {
        val links = MarkdownParser.parse("[Official](https://EXAMPLE.org/news)").replyLinks()
        val web = webReplySources("s", listOf(record("web_search", search), record("web_fetch", fetch)), null)
        val sources = mergeReplySources(links, web)
        assertEquals(2, sources.size)
        assertEquals(ReplySourceKind.entries.toSet(), sources.first().kinds)
        assertEquals("Official", sources.first().title)
        assertEquals(setOf(ReplySourceKind.SEARCH), sources.last().kinds)
        assertEquals(listOf(sources.last()), filterReplySources(sources, null, "docs START"))
        assertEquals(listOf(sources.first()), filterReplySources(sources, ReplySourceKind.FETCH, ""))
        assertEquals("https://EXAMPLE.org/news\nhttps://docs.example.org/manual", replySourceAddresses(sources))
    }

    @Test fun toolSourcesStayWithinTheSameAnswerSessionAndBuiltinDefinition() {
        val earlier = record("web_search", search)
        val fetched = record("web_fetch", fetch)
        val incorrect = listOf(record("web_fetch", fetch, "other"), record("web_search", search, owner = "external"),
            record("web_search", search, status = Status.FAILED), record("other", fetch))
        val user = message(Role.USER, textPart("question"))
        val answer = message(Role.ASSISTANT, textPart("answer"))
        val messages = listOf(user, call(earlier), answer, user, call(fetched)) + incorrect.map(::call) + listOf(answer, answer)
        val state = ChatState(sessionId = "s", messages = messages,
            records = (incorrect + earlier + fetched).associateBy { it.callId })
        assertEquals(listOf(fetched), webRecordsForAnswer(state, messages.lastIndex - 1))
        assertTrue(webRecordsForAnswer(state, messages.lastIndex).isEmpty())
        assertTrue(webRecordsForAnswer(state, 4).isEmpty())
        assertTrue(webRecordsForAnswer(state, -1).isEmpty())
    }

    @Test fun truncatedOutputUsesBoundArchiveAndMissingArchiveDoesNotInventTitles() = runBlocking {
        val truncated = record("web_fetch", "{...", archived = true)
        val items = webReplySources("s", listOf(truncated)) { session, call ->
            assertEquals("s", session)
            assertEquals(truncated.callId, call)
            Json.parseToJsonElement(fetch).jsonObject
        }
        assertEquals("Read page", items.single().title)
        assertTrue(webReplySources("s", listOf(truncated)) { _, _ -> error("deleted") }.isEmpty())
        assertTrue(webReplySources("other", listOf(truncated)) { _, _ -> fail("wrong session"); null }.isEmpty())
    }
}
