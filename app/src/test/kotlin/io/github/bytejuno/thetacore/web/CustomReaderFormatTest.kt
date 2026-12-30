package io.github.bytejuno.thetacore.web

import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomReaderFormatTest {
    @get:Rule val files = TemporaryFolder()
    private val text = WebProfile(WebService.CUSTOM, "https://other.test/read", key = "secret-reader",
        readerFormat = ReaderFormat.TEXT)
    private val html = text.copy(readerFormat = ReaderFormat.HTML)
    private val target = "https://web.test/news/today"

    @Test fun oldProfilesKeepJsonAndNewFormatsAreRestrictedToCustomReaders() {
        val old = WebProfile(WebService.CUSTOM, "https://web.test/reader")
        assertFalse("readerFormat" in old.encode())
        assertEquals(old, WebProfile.decode(old.encode()))
        assertEquals("application/json", old.request(target, null).header("Accept"))
        assertEquals("hello", old.previewResult("""{"content":"hello"}""", true))
        for (profile in listOf(text, html)) {
            assertEquals(profile, WebProfile.decode(profile.encode()))
            profile.validate(true)
            assertThrows(IllegalArgumentException::class.java) { profile.validate(false) }
            assertThrows(IllegalArgumentException::class.java) { profile.copy(service = WebService.DEEPSEEK).validate(true) }
            assertFalse(profile.preview(true).contains("secret-reader"))
        }
        val bad = JsonObject(old.encode() + ("readerFormat" to JsonPrimitive("file")))
        assertThrows(IllegalArgumentException::class.java) { WebProfile.decode(bad) }
    }

    @Test fun markdownSurvivesEncryptedColdStartAndKeepsWhitespace() = runBlocking<Unit> {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = AesGcmSecretCipher("response-format") { key }
        suspend fun open(action: suspend (WebSearchSettingsStore) -> Unit) {
            val job = SupervisorJob()
            try { action(WebSearchSettingsStore(files.root, cipher, CoroutineScope(job + Dispatchers.IO))) }
            finally { job.cancelAndJoin() }
        }
        open { it.save(WebSearchSettings(SearchBackend.DUCKDUCKGO, WebSearchSettings.DUCKDUCKGO_ENDPOINT, "", fetch = text)) }
        assertFalse(files.root.resolve("web-search.bin").readText().contains(text.key))
        open { store ->
            assertEquals(text, store.read().value!!.fetch)
            WebToolsTest.LocalHttps().use { local ->
                val body = "# 中文\n\n    code\n\n👉 **done**\n"
                local.enqueue(body, "text/markdown; charset=utf-8")
                val result = WebFetchTool(local.http(), store) { it.name }.call(
                    buildJsonObject { put("url", "$target#local") }, ToolEnv("run", "session", "call", false, { _, _ -> }))
                val page = result.structured!!.jsonObject
                assertEquals(body, page.webText("text"))
                assertEquals(body, text.previewResult(body, true))
                assertEquals("custom", page.webText("source"))
                assertEquals(target, page.webText("url"))
                val req = local.server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("other.test", req.url.host)
                assertEquals("text/markdown, text/plain", req.headers["Accept"])
                assertEquals("Bearer secret-reader", req.headers["Authorization"])
                assertEquals(1, local.server.requestCount)
            }
        }
    }

    @Test fun htmlRemovesHiddenContentAndUsesPageAddressForLinksWithoutExtraRequests() = runBlocking<Unit> {
        WebToolsTest.LocalHttps().use { local ->
            val body = """<title>News</title><main>Today <script>hidden()</script><a href="next">more</a>
                <img src="https://web.test/pixel"><form>private</form></main>"""
            local.enqueue(body, "text/html; charset=utf-8")
            val page = fetchPage(local.http(), target, html)
            assertEquals(target, page.webText("url"))
            assertEquals("News", page.webText("title"))
            assertEquals("Today more", page.webText("text"))
            assertEquals("https://web.test/news/next", page.webText("links.0.url"))
            assertEquals("News\nToday more", html.previewResult(body, true))
            assertEquals(1, local.server.requestCount)
            assertEquals("text/html, application/xhtml+xml", local.server.takeRequest(2, TimeUnit.SECONDS)!!.headers["Accept"])
        }
    }

    @Test fun typeMismatchEmptyContentAndBinaryResponsesAreNotReturnedAsText() = runBlocking<Unit> {
        WebToolsTest.LocalHttps().use { local ->
            for ((profile, type, body) in listOf(
                Triple(text, "application/json", """{"error":"denied"}"""),
                Triple(text, "application/octet-stream", "data"),
                Triple(text, "text/html", "<main>login</main>"),
                Triple(text, "text/plain", "\n  "),
                Triple(text, "text/plain", "A\u0000B"),
                Triple(html, "text/plain", "wrong format"),
                Triple(html, "text/html", "<script>hidden</script>"),
            )) {
                local.enqueue(body, type)
                val error = runCatching { fetchPage(local.http(), target, profile) }.exceptionOrNull()
                assertEquals(WebError.RESPONSE, (error as WebFailure).reason)
            }
            local.enqueue("  leading", "text/plain")
            assertEquals("  leading", fetchPage(local.http(), target, text).webText("text"))
        }
    }
}
