package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ChatTitlesTest {
    private val chat = OpenAiRunSnapshot(OpenAiProviderSettings("chat", "https://example.invalid/v1", "chat"), NoAuthCredentials)
    private val model = OpenAiRunSnapshot(OpenAiProviderSettings("titles", "https://example.invalid/v1", "compact",
        systemPrompt = "chat-only", reasoningLevels = listOf("medium", "low")), NoAuthCredentials)
    private fun ChatRequest.question(): String {
        assertEquals(Role.USER, messages.single().role)
        return (messages.single().parts.single() as ContentPart.Text).text
    }

    @Test fun titleRequestLimitsExcerptsAndOmitsToolsChatInstructionsAndAnswerByDefault() {
        val question = "🌿".repeat(1200)
        val answer = "文".repeat(800)
        fun request(config: TitlePreferences) = titleRequest(TitleSeed(config, chat, question + "trailing"), answer + "hidden", model)
        val base = TitlePreferences(enabled = true, length = 12)
        val result = request(base)
        assertEquals("compact", result.model)
        assertEquals("Question\n$question", result.question())
        assertTrue(result.tools.isEmpty())
        assertEquals(ToolChoice.None, result.toolChoice)
        assertEquals(256, result.maxOutputTokens)
        assertEquals("low", result.reasoningLevel)
        assertTrue(requireNotNull(result.system).contains("12"))
        assertFalse(requireNotNull(result.system).contains("chat-only"))
        val both = request(base.copy(includeReply = true, reasoning = "medium"))
        assertEquals("Question\n$question\nAnswer\n$answer", both.question())
        assertEquals("medium", both.reasoningLevel)
        assertNull(request(base.copy(reasoning = "unsupported")).reasoningLevel)
        assertNull(request(base.copy(reasoning = null)).reasoningLevel)
    }

    @Test fun handlesQuotesAndUnicodeAndRejectsExplanationsOrMarkup() {
        assertEquals("山城🌿", cleanChatTitle("  “山城🌿周末”  ", 3))
        assertEquals("Walk", cleanChatTitle("\"Walk\"", 12))
        for (bad in listOf("", "   ", "one\ntwo", "one\u2028two", "one\u2029two", "<think>maybe</think>", "# heading",
                "a\tb", "~~~code~~~", "x".repeat(513))) assertNull(bad, cleanChatTitle(bad, 24))
    }

    @Test fun flaggedExcerptsNeverReachTheTitleProviderAndUnsafeResultsAreIgnored() = runBlocking {
        val config = TitlePreferences(enabled = true, includeReply = true)
        var requests = 0
        val runtime = ChatTitles(config, {}) { _, _ -> requests++; "密码" }
        suspend fun attempt(question: String, answer: String) {
            runtime.suggest(TitleSeed(config, chat, question), answer) { fail("Unexpected title") }
        }
        attempt("我的验证码", "Reply")
        attempt("Question", "Your password")
        assertEquals(0, requests)
        attempt("Question", "Reply")
        assertEquals(1, requests)
    }

    @Test fun shortenedTitlePrefersAWordBoundaryAndKeepsUnspacedLanguagesAndWholeCharacters() {
        assertEquals("Lakeside", cleanChatTitle("Lakeside Walk", 12))
        assertEquals("Lakeside Sun", cleanChatTitle("Lakeside Sun Walk", 12))
        assertEquals("沿湖散步", cleanChatTitle("沿湖散步路线", 4))
        assertEquals("长江🌿", cleanChatTitle("长江🌿漫步", 3))
        assertEquals("Caf", cleanChatTitle("Cafe\u0301☀", 4))
        assertEquals("abcdefgh", cleanChatTitle("abcdefghijkl", 8))
    }

    @Test fun quickDisableAndReenableNeverRestoresAnOldRequest() = runBlocking {
        val initial = TitlePreferences(enabled = true)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var committed: String? = null
        val titles = ChatTitles(initial, {}) { _, _ ->
            started.complete(Unit)
            withContext(NonCancellable) { release.await() }
            "Late title"
        }
        val job = launch { titles.suggest(TitleSeed(initial, chat, "Question"), "Answer") { committed = it } }
        withTimeout(5000) { started.await() }
        try {
            titles.save(TitlePreferences())
            titles.save(initial)
        } finally { release.complete(Unit) }
        job.join()
        assertNull(committed)
        assertNotSame(initial, titles.preferences.value)
    }
}
