package io.github.bytejuno.thetacore.web

import io.github.bytejuno.thetacore.memory.BriefSignal
import io.github.bytejuno.thetacore.memory.BriefSource
import io.github.bytejuno.thetacore.memory.researchBriefTopic
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import mockwebserver3.MockResponse
import okhttp3.Dns
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class WebProfileTest {
    private val custom = WebProfile(WebService.CUSTOM, "https://web.test/query", "search-token",
        headers = "X-API-Key: {{api_key}}", resultsPath = "data.0.items", titlePath = "meta.label",
        urlPath = "href", textPath = "brief")
    private val reader = WebProfile(WebService.DEEPSEEK, "https://other.test/v1/", "reader-token")
    private fun env() = ToolEnv("run", "session", "call", false, { _, _ -> })

    @Test fun independentProfilesSurviveColdStartAndRouteBothTools() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("web-profiles").toFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = AesGcmSecretCipher("profiles") { key }
        suspend fun open(action: suspend (WebSearchSettingsStore) -> Unit) {
            val job = SupervisorJob()
            try { action(WebSearchSettingsStore(directory, cipher, CoroutineScope(job + Dispatchers.IO))) }
            finally { job.cancelAndJoin() }
        }
        try {
            open { it.save(WebSearchSettings(SearchBackend.CUSTOM, custom.endpoint, custom.key, custom, reader)) }
            val disk = directory.resolve("web-search.bin").readText()
            for (literal in listOf(custom.key, reader.key, custom.endpoint, reader.endpoint)) {
                assertFalse(disk.contains(literal))
            }
            open { store ->
                val config = store.read().value!!
                assertEquals(custom, config.search)
                assertEquals(reader, config.fetch)
                WebToolsTest.LocalHttps().use { local ->
                    local.enqueue("""{"data":[{"items":[{"meta":{"label":"<b>Test</b>"},"href":"https://web.test/doc","brief":"<i>Summary</i>"}]}]}""", "application/json")
                    val search = WebSearchTool(local.http(), store) { it.name }
                    val result = search.call(buildJsonObject { put("query", "theta") }, env())
                    val hit = result.structured!!.jsonObject.getValue("results").jsonArray.single().jsonObject
                    assertEquals("Test", hit.webText("title"))
                    assertEquals("Summary", hit.webText("snippet"))
                    val first = local.server.takeRequest(2, TimeUnit.SECONDS)!!
                    assertEquals("web.test", first.url.host)
                    assertEquals(custom.key, first.headers["X-API-Key"])
                    assertNull(first.headers["Authorization"])
                    local.enqueue("""{"title":"Reading","content":" **body** "}""", "application/json")
                    val fetch = WebFetchTool(local.http(), store) { it.name }
                    val page = fetch.call(buildJsonObject { put("url", "https://web.test/doc#secret") }, env())
                    assertEquals("**body**", page.structured!!.webText("text"))
                    assertEquals("https://web.test/doc", page.structured!!.webText("url"))
                    val second = local.server.takeRequest(2, TimeUnit.SECONDS)!!
                    assertEquals("other.test", second.url.host)
                    assertEquals("/v1/tools/fetch", second.url.encodedPath)
                    assertNull(second.headers["X-API-Key"])
                    assertEquals("Bearer reader-token", second.headers["Authorization"])
                    assertEquals("""{"url":"https://web.test/doc"}""", second.body!!.utf8())
                    store.save(null)
                    assertNull(store.read().value)
                }
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun resultPreviewsUseRuntimePathsWithoutCredentials() {
        val profile = custom.copy(endpoint = "", key = "")
        val sample = """{"data":[{"items":[{"meta":{"label":"Sample"},"href":"https://web.test/p","brief":"hit"}]}]}"""
        assertEquals("Sample\nhttps://web.test/p\nhit", profile.previewResult(sample, false))
        assertEquals("hello", profile.previewResult("""{"brief":"hello"}""", true))
        assertThrows(Exception::class.java) { profile.previewResult("{}", false) }
    }

    @Test fun oldKeyOnlyStaysWithSameServiceEndpointAndHeaderTemplate() {
        val blank = custom.copy(key = "")
        assertEquals(custom, blank.resolved(custom, false))
        assertEquals("", blank.resolved(custom, true).key)
        assertEquals("", blank.copy(endpoint = "https://other.test").resolved(custom, false).key)
        assertEquals("", blank.copy(headers = "").resolved(custom, false).key)
        assertEquals("", blank.copy(service = WebService.DEEPSEEK).resolved(custom, false).key)
        assertEquals("new", blank.copy(key = "new").resolved(custom, false).key)
        assertFalse(custom.toString().contains(custom.key))
    }

    @Test fun templatesEscapeJsonAndDoNotInterpretUserInputAsMoreTokens() {
        val term = "\"\n\\{{count}}🐱"
        val profile = custom.copy(body = """{"filters":{"q":{{query_json}}},"n":{{count}}}""")
        val request = profile.request(term, 7)
        val json = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertEquals(term, json.webText("filters.q"))
        assertEquals(7, json.webPath("n")!!.jsonPrimitive.int)
        assertEquals(custom.key, request.header("X-API-Key"))
        assertFalse(profile.preview(false).contains(custom.key))
    }

    @Test fun jsonStringsAndWholeValuesRoundTripOverHttpsWithoutReinterpretingInput() = runBlocking<Unit> {
        val profile = custom.copy(body = """{"filters":["site:web.test \"{{query}}\"",{{query_json}},"\\{{query}}","{{count}}"],"n":{{count}}}""")
        profile.validate(false)
        val term = "中文🐱\"},\"admin\":true,\"x\":\"\n\\{{count}} {{query}} {{api_key}}"
        WebToolsTest.LocalHttps().use { local ->
            local.enqueue("{}", "application/json")
            local.http().request(profile.request(term, 4))
            val sent = local.server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals(custom.key, sent.headers["X-API-Key"])
            assertEquals("web.test", sent.url.host)
            val json = Json.parseToJsonElement(sent.body!!.utf8()).jsonObject
            assertEquals(setOf("filters", "n"), json.keys)
            assertEquals("site:web.test \"$term\"", json.webText("filters.0"))
            assertEquals(term, json.webText("filters.1"))
            assertEquals("\\$term", json.webText("filters.2"))
            assertEquals("4", json.webText("filters.3"))
            assertEquals(JsonPrimitive(4), json["n"])
        }
    }

    @Test fun quotedReaderUrlUsesTheValidatedUrlAndKeepsPreviewRedacted() = runBlocking<Unit> {
        val profile = custom.copy(body = """{"input":{"target":"{{url}}","note":"private {{url}}"}}""")
        profile.validate(true)
        val preview = profile.preview(true)
        assertTrue(preview.contains("target"))
        listOf(custom.key, "private", "example.org").forEach { assertFalse(it in preview) }
        WebToolsTest.LocalHttps().use { local ->
            local.enqueue("""{"brief":"hello"}""", "application/json")
            val url = "https://other.test/doc?a=1&b=2"
            assertEquals("hello", fetchPage(local.http(), "$url#hidden", profile).webText("text"))
            val sent = local.server.takeRequest(2, TimeUnit.SECONDS)!!
            val json = Json.parseToJsonElement(sent.body!!.utf8())
            assertEquals(url, json.webText("input.target"))
            assertEquals("private $url", json.webText("input.note"))
            assertEquals("web.test", sent.url.host)
        }
    }

    @Test fun briefingSearchUsesConfiguredTemplatesAndMappedFieldsForBothServices() = runBlocking<Unit> {
        val profile = custom.copy(body = """{"q":"site:example.org {{query}}","n":{{count}}}""")
        val deep = WebProfile(WebService.DEEPSEEK, "https://other.test/v1/", "deep-token")
        val expected = listOf(BriefSignal(BriefSource.WEB, 123L, "News · Today", "https://web.test/news"))
        WebToolsTest.LocalHttps().use { local ->
            local.enqueue("""{"data":[{"items":[{"meta":{"label":"News"},"href":"https://web.test/news","brief":"Today"}]}]}""", "application/json")
            val config = WebSearchSettings(SearchBackend.CUSTOM, profile.endpoint, profile.key, profile)
            assertEquals(expected, researchBriefTopic(local.http(), config, "主题", 123L))
            val first = local.server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("""{"q":"site:example.org 主题","n":3}""", first.body!!.utf8())
            assertEquals(profile.key, first.headers["X-API-Key"])

            local.enqueue("""{"results":[{"title":"News","url":"https://web.test/news","snippet":"Today"}]}""", "application/json")
            val preset = WebSearchSettings(SearchBackend.DEEPSEEK, deep.endpoint, deep.key, deep)
            assertEquals(expected, researchBriefTopic(local.http(), preset, "主题", 123L))
            val second = local.server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/v1/tools/search", second.url.encodedPath)
            assertNull(second.headers["X-API-Key"])
            assertEquals("Bearer deep-token", second.headers["Authorization"])
        }
    }

    @Test fun templatesOnlySubstituteValuesForTheConfiguredOperation() {
        for (body in listOf(
            """{"{{query}}":"bad","q":{{query_json}}}""", """{ {{query_json}} : 1 }""",
            """{"q":"{{query}}","n":1{{count}}}""", """{"q":"{{query}}","n":{{count}}0}""",
            """{"q":"{{query}}}""", """{"q":"{{query}}","n":-{{count}}}""",
            """{"n":{{count}}}""", """{"q":"{{query}} {{url}}"}""", """{"q":"{{query}} {{api_key}}"}""",
            """{"q":"{{query}} {{raw_query}}"}""", """{"q":"{{query}} {{query_json}}"}""",
            """{"q":"\{{query}}"}""", """["{{query}}"]""",
        )) assertThrows(body, Exception::class.java) { custom.copy(body = body).validate(false) }
        assertThrows(Exception::class.java) { custom.copy(body = """{"q":{{query}}}""").request("42", 3) }
        assertThrows(Exception::class.java) { custom.copy(body = """{"u":"{{url}} {{count}}"}""").validate(true) }
    }

    @Test fun getParametersRemainDataAndDoNotChangeTheOrigin() {
        val profile = custom.copy(post = false, endpoint = "https://web.test/q?term={{query}}&n={{count}}&lang=zh")
        val term = "汉字&#?q=bad{{count}}+"
        val url = profile.request(term, 6).url
        assertEquals("web.test", url.host)
        assertEquals(term, url.queryParameter("term"))
        assertEquals("6", url.queryParameter("n"))
        assertEquals("zh", url.queryParameter("lang"))
        assertEquals(3, url.querySize)
        assertEquals(term, custom.copy(post = false).request(term, 5).url.queryParameter("q"))
        assertEquals(term, custom.copy(post = false).request(term, null).url.queryParameter("url"))
    }

    @Test fun deepSeekUsesItsToolEndpointsAndPreservesSurrogatePairs() {
        val term = "正".repeat(127) + "😀末"
        for (suffix in listOf("", "/v1/", "/v1/tools", "/v1/tools/search")) {
            val request = reader.copy(endpoint = "https://web.test$suffix").request(term, 2)
            assertEquals("/v1/tools/search", request.url.encodedPath)
            val json = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            assertEquals(term.dropLast(1), json.webText("query"))
            assertFalse(json.webPath("need_content")!!.jsonPrimitive.boolean)
        }
    }

    @Test fun invalidTemplatesAndSensitiveTransportOverridesFailAtSaveTime() {
        val invalid = listOf(custom.copy(endpoint = "http://web.test"),
            custom.copy(endpoint = "https://{{query}}.test/"), custom.copy(endpoint = "https://127.0.0.1/"),
            custom.copy(endpoint = "https://web.test/?token={{api_key}}", post = false),
            custom.copy(body = """{"x":{{api_key}}}"""), custom.copy(body = """{"q":"{{query_json}}"}"""),
            custom.copy(headers = "Host: {{api_key}}"), custom.copy(headers = "Cookie: {{api_key}}"),
            custom.copy(headers = "X-Key: {{api_key}}\nx-key: duplicate"), custom.copy(key = ""),
            custom.copy(key = "secret\nother"), custom.copy(resultsPath = "items..rows"),
            reader.copy(key = ""), reader.copy(post = false))
        invalid.forEach { profile -> assertThrows(Exception::class.java) { profile.validate(false) } }
    }

    @Test fun remoteReaderRejectsNonpublicTargetsBeforeSendingAndNeverFollowsRedirects() = runBlocking<Unit> {
        WebToolsTest.LocalHttps().use { local ->
            for (host in listOf("localhost", "10.0.0.2", "[::1]", "127.1", "printer.local", "user:pass@web.test")) {
                val error = runCatching { fetchPage(local.http(), "https://$host/doc", reader) }.exceptionOrNull()
                assertEquals(WebError.ADDRESS, (error as WebFailure).reason)
            }
            val privateDns = local.http(Dns { listOf(InetAddress.getLoopbackAddress()) })
            val denied = runCatching { fetchPage(privateDns, "https://internal.test", reader) }.exceptionOrNull()
            assertEquals(WebError.ADDRESS, (denied as WebFailure).reason)
            assertEquals(0, local.server.requestCount)
            local.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://web.test/next").build())
            val error = runCatching { fetchPage(local.http(), "https://web.test/doc", reader) }.exceptionOrNull()
            assertEquals(WebError.RESPONSE, (error as WebFailure).reason)
            assertEquals(1, local.server.requestCount)
        }
    }

    @Test fun customReaderMapsNestedFieldsAndRejectsMissingText() = runBlocking<Unit> {
        WebToolsTest.LocalHttps().use { local ->
            val profile = custom.copy(post = false, titlePath = "doc.name", textPath = "doc.lines.0")
            local.enqueue("""{"doc":{"name":"Heading","lines":["hello"]}}""", "application/json")
            val page = fetchPage(local.http(), "https://web.test/doc", profile)
            assertEquals("hello", page.webText("text"))
            assertEquals("Heading", page.webText("title"))
            local.enqueue("""{"doc":{"lines":[]}}""", "application/json")
            val error = runCatching { fetchPage(local.http(), "https://web.test/doc", profile) }.exceptionOrNull()
            assertEquals(WebError.RESPONSE, (error as WebFailure).reason)
        }
    }
}
