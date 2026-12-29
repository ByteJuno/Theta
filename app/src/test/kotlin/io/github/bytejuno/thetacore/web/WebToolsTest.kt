package io.github.bytejuno.thetacore.web

import android.app.Application
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.callBinding
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import io.github.bytejuno.thetacore.storage.SecretCipher
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.*
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.crypto.KeyGenerator

class WebToolsTest {
    /** The production DNS guard still validates public addresses. Only test sockets route to
     * loopback; real HTTPS verification, requests, redirects and bounded body reads execute. */
    internal class LocalHttps : AutoCloseable {
        val server = MockWebServer()
        private val certificate = HeldCertificate.Builder().commonName("web.test")
            .addSubjectAlternativeName("web.test").addSubjectAlternativeName("other.test")
            .addSubjectAlternativeName("html.duckduckgo.com")
            .addSubjectAlternativeName("api.search.brave.com").addSubjectAlternativeName("api.tavily.com").build()
        private val tls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        private val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client: OkHttpClient
        init {
            server.useHttps(tls.sslSocketFactory()); server.start()
            client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                .socketFactory(object : SocketFactory() {
                    override fun createSocket(): Socket = object : Socket() {
                        override fun connect(endpoint: SocketAddress, timeout: Int) {
                            super.connect(InetSocketAddress("127.0.0.1", server.port), timeout)
                        }
                    }
                    override fun createSocket(h: String, p: Int): Socket = error("unused")
                    override fun createSocket(h: String, p: Int, l: InetAddress, lp: Int): Socket = error("unused")
                    override fun createSocket(h: InetAddress, p: Int): Socket = error("unused")
                    override fun createSocket(h: InetAddress, p: Int, l: InetAddress, lp: Int): Socket = error("unused")
                }).build()
        }
        fun proxiedClient(proxy: Proxy): OkHttpClient =
            OkHttpClient.Builder().proxy(proxy).sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        fun http(dns: Dns = Dns { listOf(InetAddress.getByName("93.184.215.14")) }) = WebHttp(client,
            WebDns { host, completed -> completed(runCatching { dns.lookup(host) }); {} })
        fun enqueue(body: String, type: String = "text/html") {
            server.enqueue(MockResponse.Builder().body(body).addHeader("Content-Type", type).build())
        }
        override fun close() { server.close(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }
    private fun env() = ToolEnv("run", "session", "call", false, { _, _ -> })
    private fun cipher(): SecretCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmSecretCipher("test-web") { key }
    }
    private suspend fun failure(expected: WebError, action: suspend () -> Unit) {
        try { action(); fail("Expected $expected") } catch (e: WebFailure) { assertEquals(expected, e.reason) }
    }

    @Test fun addressGuardRejectsPrivateAndEncodedAddresses() = runBlocking {
        val denied = listOf("0.0.0.0", "127.0.0.1", "127.1", "2130706433", "10.1.2.3", "172.31.0.1",
            "192.168.1.1", "169.254.169.254", "100.64.0.1", "100.127.255.254", "224.0.0.1", "255.255.255.255",
            "192.0.0.9", "192.0.0.255", "192.0.2.1", "192.0.2.255", "192.88.99.1", "192.88.99.255",
            "198.51.100.1", "203.0.113.1", "::", "::1", "fe80::1", "fd7a:115c:a1e0::1", "fc00:4000::1",
            "::ffff:127.0.0.1", "64:ff9b::7f00:1", "2002:7f00:1::", "2001:db8::1")
        denied.forEach { assertFalse(it, publicWebAddress(InetAddress.getByName(it))) }
        listOf("1.1.1.1", "8.8.8.8", "192.0.78.24", "192.0.80.1", "192.2.1.1", "192.0.1.255",
            "192.0.3.0", "192.88.98.255", "192.88.100.0", "100.63.255.255", "100.128.0.0",
            "198.17.255.255", "198.18.0.1", "198.19.255.255", "198.20.0.0", "198.51.99.255",
            "198.51.101.0", "203.0.112.255", "203.0.114.0", "fc00::1", "fc00:3fff:ffff:ffff:ffff:ffff:ffff:ffff",
            "fdfe:dcba:9876::1", "fdfe:dcba:9876::6ef", "4000::246", "4000:3fff::1", "f000::1",
            "2606:4700:4700::1111").forEach { assertTrue(it, publicWebAddress(InetAddress.getByName(it))) }
        for (url in listOf("http://example.org", "file:///tmp/secret", "data:text/plain,secret", "ftp://example.org", "https://a:b@example.org")) {
            failure(WebError.ADDRESS) { webUrl(url) }
        }
        LocalHttps().use { local ->
            failure(WebError.ADDRESS) { local.http(Dns { listOf(InetAddress.getLoopbackAddress()) }).get("https://web.test") }
            failure(WebError.ADDRESS) { local.http(Dns { listOf(InetAddress.getByName("8.8.8.8"), InetAddress.getLoopbackAddress()) }).get("https://web.test") }
            assertEquals(0, local.server.requestCount)
            for (fakeIp in listOf("198.18.0.42", "fc00::42", "fdfe:dcba:9876::6ef", "4000::246", "f000::42")) {
                local.enqueue("ok-$fakeIp", "text/plain")
                assertEquals("ok-$fakeIp", local.http(Dns { listOf(InetAddress.getByName(fakeIp)) }).get("https://web.test").bytes.decodeToString())
            }
            val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
            val worker = Thread {
                while (!listener.isClosed) {
                    val client = try { listener.accept() } catch (_: java.io.IOException) { break }
                    Thread {
                        client.use { downstream ->
                            val input = downstream.getInputStream()
                            var state = 0
                            while (state < 4) {
                                val b = input.read()
                                if (b < 0) return@use
                                state = when {
                                    state == 0 && b == '\r'.code -> 1
                                    state == 1 && b == '\n'.code -> 2
                                    state == 2 && b == '\r'.code -> 3
                                    state == 3 && b == '\n'.code -> 4
                                    else -> 0
                                }
                            }
                            Socket("127.0.0.1", local.server.port).use { upstream ->
                                downstream.getOutputStream().apply {
                                    write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                                    flush()
                                }
                                val pump = Thread { runCatching { input.copyTo(upstream.getOutputStream()); upstream.shutdownOutput() } }
                                    .apply { isDaemon = true; start() }
                                runCatching { upstream.getInputStream().copyTo(downstream.getOutputStream()); downstream.shutdownOutput() }
                                pump.join(2_000)
                            }
                        }
                    }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true; start() }
            val proxied = local.proxiedClient(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", listener.localPort)))
            try {
                val brokenDns = WebDns { _, done -> done(Result.failure(java.io.IOException("poisoned"))); {} }
                local.enqueue("proxied-web-ok", "text/plain")
                assertEquals("proxied-web-ok", WebHttp(proxied, brokenDns).get("https://web.test").bytes.decodeToString())
                failure(WebError.ADDRESS) { WebHttp(proxied, brokenDns).get("https://127.0.0.1") }
            } finally {
                runCatching { listener.close() }
                worker.join(1_000)
                proxied.connectionPool.evictAll()
                proxied.dispatcher.executorService.shutdown()
            }
        }
    }

    @Test fun htmlExtractionAndRedirectsUseRealHttpsWithoutCredentials() = runBlocking {
        LocalHttps().use { local ->
            local.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://other.test/page").build())
            local.enqueue("<title>News &amp; facts</title><nav>noise</nav><main><h1>Hello</h1><p>中文 &amp; 😀</p>" +
                "<script>secret()</script><div hidden>hidden</div><a href='/next'>Next</a> <a href='javascript:evil()'>Bad</a></main>")
            val page = extractWebPage(local.http().get("https://web.test/start"))
            assertEquals("News & facts", page["title"]!!.jsonPrimitive.content)
            assertEquals("Hello 中文 & 😀 Next Bad", page["text"]!!.jsonPrimitive.content)
            assertEquals("https://other.test/next", page["links"]!!.jsonArray.single().jsonObject["url"]!!.jsonPrimitive.content)
            repeat(2) {
                val request = local.server.takeRequest(2, TimeUnit.SECONDS)!!
                assertNull(request.headers["Authorization"]); assertNull(request.headers["Cookie"])
            }
        }
    }

    @Test fun redirectRechecksDnsAndNeverFollowsSearchCredentials() = runBlocking {
        LocalHttps().use { local ->
            val dns = Dns { host -> listOf(InetAddress.getByName(if (host == "web.test") "8.8.8.8" else "127.0.0.1")) }
            local.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://private.test").build())
            failure(WebError.ADDRESS) { local.http(dns).get("https://web.test") }
            assertEquals(1, local.server.requestCount)
            local.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://other.test").build())
            failure(WebError.RESPONSE) { local.http().request(searchRequest(
                WebSearchSettings(SearchBackend.BRAVE, WebSearchSettings.BRAVE_ENDPOINT, "fixture-key"), "query", 3)) }
            assertEquals(2, local.server.requestCount)
            local.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://web.test").build())
            failure(WebError.ADDRESS) { local.http().get("https://web.test") }
        }
    }

    @Test fun boundsRejectDeclaredChunkedAndCompressedOversizeAndDoNotRetry503() = runBlocking {
        LocalHttps().use { local ->
            local.enqueue("a".repeat(WEB_DOWNLOAD_LIMIT + 1))
            failure(WebError.DOWNLOAD) { local.http().get("https://web.test") }
            local.server.enqueue(MockResponse.Builder().chunkedBody("a".repeat(WEB_DOWNLOAD_LIMIT + 1), 8192).build())
            failure(WebError.DOWNLOAD) { local.http().get("https://web.test") }
            val compressed = okio.Buffer()
            okio.GzipSink(compressed).use { gzip ->
                val raw = okio.Buffer().writeUtf8("a".repeat(WEB_DOWNLOAD_LIMIT + 1)); gzip.write(raw, raw.size)
            }
            local.server.enqueue(MockResponse.Builder().body(compressed).addHeader("Content-Encoding", "gzip").build())
            failure(WebError.DOWNLOAD) { local.http().get("https://web.test") }
            local.server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            failure(WebError.NETWORK) { local.http().get("https://web.test") }
            assertEquals(4, local.server.requestCount)
        }
    }

    @Test fun cancellationClosesAnInFlightHttpsCall() = runBlocking {
        LocalHttps().use { local ->
            local.server.enqueue(MockResponse.Builder().body("delayed").bodyDelay(30, TimeUnit.SECONDS).build())
            val job = launch(Dispatchers.IO) { local.http().get("https://web.test") }
            assertNotNull(withContext(Dispatchers.IO) { local.server.takeRequest(3, TimeUnit.SECONDS) })
            withTimeout(3000) { job.cancelAndJoin() }
            withTimeout(3000) { while (local.client.dispatcher.runningCallsCount() > 0) delay(10) }
        }
    }

    @Test fun sharedPoolCannotBypassDnsGuardAndTlsHostnameRemainsVerified() = runBlocking {
        LocalHttps().use { local ->
            local.enqueue("cached private route")
            // Another host feature is allowed to use private DNS and populate the shared pool.
            val other = local.client.newBuilder().dns { listOf(InetAddress.getLoopbackAddress()) }
                .protocols(listOf(Protocol.HTTP_1_1)).build()
            withContext(Dispatchers.IO) {
                other.newCall(Request.Builder().url("https://web.test").build()).execute().use { it.body.string() }
            }
            // OkHttp also includes the DNS policy in its pool identity. It must create a
            // new validated public route, rather than reuse the existing private one.
            local.enqueue("validated public route")
            assertEquals("validated public route", local.http().get("https://web.test").bytes.toString(Charsets.UTF_8))
            val privateRequest = local.server.takeRequest(2, TimeUnit.SECONDS)!!
            val publicRequest = local.server.takeRequest(2, TimeUnit.SECONDS)!!
            assertNotEquals(privateRequest.connectionIndex, publicRequest.connectionIndex)
            assertEquals(2, local.server.requestCount)
            failure(WebError.NETWORK) { local.http().get("https://wrong-certificate.test") }
            assertEquals(2, local.server.requestCount)
        }
    }

    @Test fun rebindingOnNextHopIsDeniedAndSameHopUsesOnlyOneDnsLookup() = runBlocking {
        LocalHttps().use { local ->
            var lookups = 0
            val dns = Dns { listOf(InetAddress.getByName(if (++lookups == 1) "8.8.8.8" else "127.0.0.1")) }
            local.server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/next").build())
            failure(WebError.ADDRESS) { local.http(dns).get("https://web.test") }
            assertEquals(2, lookups); assertEquals(1, local.server.requestCount)
        }
    }

    @Test fun customBackendRequestsAndResponsesAreBounded() = runBlocking {
        val root = Files.createTempDirectory("web-settings-test").toFile()
        try {
            val store = WebSearchSettingsStore(root, cipher())
            LocalHttps().use { local ->
                val tool = WebSearchTool(local.http(), store) { it.name }
                for (config in listOf(WebSearchSettings(SearchBackend.SEARXNG, "https://web.test/search", ""),
                    WebSearchSettings(SearchBackend.BRAVE, WebSearchSettings.BRAVE_ENDPOINT, "fixture-key"),
                    WebSearchSettings(SearchBackend.TAVILY, WebSearchSettings.TAVILY_ENDPOINT, "fixture-key"))) {
                    val backend = config.backend
                    store.save(config)
                    val entry = """{"title":"<b>Title</b>","url":"https://example.org/a","description":"Brave snippet","content":"Other snippet","publishedDate":"2026-01-01"}"""
                    val array = "[$entry,{\"url\":\"javascript:evil()\"}]"
                    local.enqueue(if (backend == SearchBackend.BRAVE) "{\"web\":{\"results\":$array}}" else "{\"results\":$array}", "application/json")
                    val result = tool.call(buildJsonObject { put("query", "中文 & query"); put("count", 2) }, env())
                    assertFalse(result.text, result.isError)
                    val row = result.structured!!.jsonObject["results"]!!.jsonArray.single().jsonObject
                    assertEquals("Title", row["title"]!!.jsonPrimitive.content)
                    assertEquals("2026-01-01", row["publishedAt"]!!.jsonPrimitive.content)
                    val request = local.server.takeRequest(2, TimeUnit.SECONDS)!!
                    when (backend) {
                        SearchBackend.CUSTOM, SearchBackend.DEEPSEEK -> error("Covered by WebProfileTest")
                        SearchBackend.DUCKDUCKGO -> error("Expected a custom backend")
                        SearchBackend.SEARXNG -> { assertEquals("中文 & query", request.url!!.queryParameter("q")); assertEquals("json", request.url!!.queryParameter("format")); assertNull(request.headers["Authorization"]) }
                        SearchBackend.BRAVE -> { assertEquals("fixture-key", request.headers["X-Subscription-Token"]); assertEquals("2", request.url!!.queryParameter("count")) }
                        SearchBackend.TAVILY -> { assertEquals("Bearer fixture-key", request.headers["Authorization"]); assertEquals("POST", request.method)
                            val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
                            assertEquals("中文 & query", body["query"]!!.jsonPrimitive.content); assertEquals(2, body["max_results"]!!.jsonPrimitive.int) }
                    }
                    assertFalse(result.toString().contains("fixture-key"))
                }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun freshInstallPostsUnicodeAndReturnsBoundedOrganicResultsWithoutUsingCipher() = runBlocking {
        val root = Files.createTempDirectory("web-default-test").toFile()
        val untouched = object : SecretCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray = throw AssertionError("Unexpected encrypt")
            override fun decrypt(ciphertext: ByteArray): ByteArray = throw AssertionError("Unexpected decrypt")
        }
        try {
            val store = WebSearchSettingsStore(root, untouched)
            LocalHttps().use { local ->
                val query = "中".repeat(1996) + " +&?"
                fun row(href: String, title: String = "Link", more: String = "", css: String = "") =
                    "<div class='result $css'><a class='result__a' href='$href'>$title</a>$more</div>"
                val url = "https://example.org/a%2Fb?x=%26"
                val wrapped = "/l/?uddg=" + URLEncoder.encode("$url#fragment", "UTF-8")
                local.enqueue(buildString {
                    append("<div id='links'>")
                    append(row("https://ads.test", css = "result--ad")); append(row("https://ads.test", more = "<b class='badge--ad'>Ad</b>"))
                    listOf("/y.js?id=1", "/l/", "/l/?uddg=https%253A%252F%252Fexample.org", "http://example.org", "javascript:void(0)",
                        "https://user:pwd@example.org", "https://127.0.0.1", "https://[::1]", "https://example.org/" + "a".repeat(2048)).forEach { append(row(it)) }
                    append(row(wrapped, "A".repeat(520), "<span class='result__snippet'>${"文".repeat(2001)}</span>"))
                    append(row("$url#other")); append(row("https://another.org/", "Second")); append(row("https://last.org/")); append("</div>")
                }, "application/xhtml+xml; charset=UTF-8")
                val tool = WebSearchTool(local.http(), store) { it.name }
                val result = tool.call(buildJsonObject { put("query", query); put("count", 2) }, env())
                assertFalse(result.text, result.isError)
                val obj = result.structured!!.jsonObject
                assertEquals("duckduckgo", obj["source"]!!.jsonPrimitive.content)
                val rows = obj["results"]!!.jsonArray.map { it.jsonObject }
                assertEquals(listOf(url, "https://another.org/"), rows.map { it["url"]!!.jsonPrimitive.content })
                assertEquals("A".repeat(512), rows.first()["title"]!!.jsonPrimitive.content)
                assertEquals("文".repeat(2000), rows.first()["snippet"]!!.jsonPrimitive.content)
                assertEquals(JsonNull, rows.first()["publishedAt"])
                val request = local.server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals(WebSearchSettings.DUCKDUCKGO_ENDPOINT, request.url.toString()); assertEquals("POST", request.method)
                assertEquals("text/html,application/xhtml+xml", request.headers["Accept"])
                assertEquals("application/x-www-form-urlencoded", request.headers["Content-Type"])
                assertEquals("q=$query", URLDecoder.decode(request.body!!.utf8(), "UTF-8"))
                assertNull(request.headers["Authorization"]); assertNull(request.headers["Cookie"]); assertNull(request.headers["X-Subscription-Token"])
                assertFalse(root.resolve("web-search.bin").exists())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun defaultDistinguishesEmptyResultsFromChallengeAndUnexpectedResponses() = runBlocking {
        val root = Files.createTempDirectory("web-challenge-test").toFile()
        try {
            val store = WebSearchSettingsStore(root, cipher())
            LocalHttps().use { local ->
                val tool = WebSearchTool(local.http(), store) { it.name }
                suspend fun search() = tool.call(buildJsonObject { put("query", "test") }, env())
                val empty = "<div class='no-results'>No matches</div>"
                for (markup in listOf("<form id='challenge-form'></form>", "<div class='anomaly-modal'></div>",
                    "<input name='captcha'>", "<iframe src='/captcha'></iframe>")) {
                    local.enqueue(empty + markup)
                    val r = search(); assertTrue(r.isError); assertEquals("RATE_LIMITED", r.text)
                }
                for (code in listOf(202, 429)) {
                    local.server.enqueue(MockResponse.Builder().code(code).body(empty).addHeader("Content-Type", "text/html").build())
                    val r = search(); assertTrue(r.isError); assertEquals("RATE_LIMITED", r.text)
                }
                for (code in listOf(204, 206)) {
                    local.server.enqueue(MockResponse.Builder().code(code).build())
                    val r = search()
                    assertTrue(r.isError)
                    assertEquals("RESPONSE", r.text)
                }
                local.enqueue("<p>Service message</p>"); assertTrue(search().isError)
                local.enqueue(empty, "text/plain"); assertTrue(search().isError)
                local.enqueue(empty)
                val r = search(); assertFalse(r.text, r.isError); assertEquals(JsonArray(emptyList()), r.structured!!.jsonObject["results"])
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun unreadableSettingsStopSearchBeforeDns() = runBlocking {
        val root = Files.createTempDirectory("web-unreadable-test").toFile()
        try {
            val damaged = byteArrayOf(1, 2, 3); root.resolve("web-search.bin").writeBytes(damaged)
            val store = WebSearchSettingsStore(root, cipher())
            LocalHttps().use { local ->
                val tool = WebSearchTool(local.http(Dns { throw AssertionError("Unexpected lookup") }), store) { it.name }
                val result = tool.call(buildJsonObject { put("query", "test") }, env())
                assertTrue(result.isError); assertEquals("SETTINGS", result.text); assertEquals(0, local.server.requestCount)
                assertArrayEquals(damaged, root.resolve("web-search.bin").readBytes())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun searxRequestReplacesReservedQueryParametersAndKeepsFilters() {
        val settings = WebSearchSettings(SearchBackend.SEARXNG,
            "https://web.test/search?q=old&q=older&format=html&language=zh", "")
        val request = searchRequest(settings, "new query", 5)
        assertEquals(listOf("new query"), request.url.queryParameterValues("q"))
        assertEquals(listOf("json"), request.url.queryParameterValues("format"))
        assertEquals("zh", request.url.queryParameter("language"))
    }

    @Test fun getSearchPreservesMaximumLengthUnicodeQueryThroughHttps() = runBlocking {
        val query = "中".repeat(2000)
        LocalHttps().use { local ->
            for (backend in listOf(SearchBackend.SEARXNG, SearchBackend.BRAVE)) {
                val settings = if (backend == SearchBackend.SEARXNG)
                    WebSearchSettings(backend, "https://web.test/search", "")
                else WebSearchSettings(backend, WebSearchSettings.BRAVE_ENDPOINT, "fixture-key")
                local.enqueue("{}", "application/json")
                val response = local.http().request(searchRequest(settings, query, 5))
                assertEquals("{}", response.bytes.toString(Charsets.UTF_8))
                val request = local.server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals(listOf(query), request.url!!.queryParameterValues("q"))
            }
            // Accepting generated search URLs must not relax the raw fetch/endpoint limit.
            failure(WebError.ADDRESS) { local.http().get("https://web.test/" + "x".repeat(8192)) }
            assertEquals(2, local.server.requestCount)
        }
    }

    @Test fun actualWebToolStoresLargeBodyInSessionBlobAndHonorsDeny() = runBlocking {
        val root = Files.createTempDirectory("web-ledger-test")
        val budget = PluginExecutionBudget()
        try {
            LocalHttps().use { local ->
                val text = "网页正文😀 ".repeat(6000).trim()
                local.enqueue("<main>$text</main>")
                SqliteInvocationStore.open(root.resolve(AgentDatabase.FILE_NAME), androidx.sqlite.driver.bundled.BundledSQLiteDriver()).use { store ->
                    var denied = false
                    val tool = WebFetchTool(local.http()) { it.name }
                    val service = HostToolBridgeRoot(budget).initialize(webTools = listOf(tool), policy = ApprovalPolicy(denied = { denied })) { store }
                    val d = service.catalog.freeze("run").values.single { it.toolKey == "host/web_fetch" }
                    fun input(step: String) = InvocationInput(BindingValue.copyOf(callBinding("test", step, null, 0, "wire")),
                        "chain", "session", "run", step, 0, """{"url":"https://web.test/page"}""", d, true, Risk.READ)
                    val i = input("read"); service.prepare(i); service.dispatch(i.binding.callId)
                    withTimeout(10_000) { service.awaitObservedExit(i.binding.callId) }
                    val r = service.ledger.get(i.binding.callId)!!
                    assertEquals(Status.SUCCEEDED, r.state); assertEquals(Effect.NONE, r.result!!.effect)
                    assertTrue(r.result!!.text.toByteArray().size <= 32 * 1024); assertTrue(r.result!!.text.contains("Truncated"))
                    val ref = r.result!!.output!!.raw
                    val bytes = java.io.ByteArrayOutputStream(); var offset = 0L
                    while (offset < ref.sizeBytes) { val chunk = service.ledger.readSessionBlob("session", ref.id, offset).second; bytes.write(chunk); offset += chunk.size }
                    val raw = Json.decodeFromString(RawToolOutput.serializer(), bytes.toString("UTF-8"))
                    assertEquals(text, raw.structured!!.jsonObject["text"]!!.jsonPrimitive.content)
                    assertTrue(service.ledger.readSessionBlob("other", ref.id, 0).second.isNotEmpty())
                    assertThrows(BlobReadException::class.java) { service.ledger.readSessionBlob("other", "f".repeat(64), 0) }
                    denied = true
                    assertEquals(Status.REJECTED, (service.prepare(input("denied")) as Mutation.Applied).record.state)
                    assertEquals(1, local.server.requestCount)
                }
            }
        } finally { budget.close(); root.toFile().deleteRecursively() }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class WebToolMessagesTest {
    @Test fun rateLimitAdviceReflectsWhichToolMadeTheRequest() = runBlocking {
        WebToolsTest.LocalHttps().use { local ->
            val app = RuntimeEnvironment.getApplication()
            val tools = WebRuntime.tools(app, local.http()).associateBy { it.id }
            val env = ToolEnv("run", "session", "call", false, { _, _ -> })
            local.server.enqueue(MockResponse.Builder().code(429).build())
            val fetch = tools.getValue("web_fetch").call(buildJsonObject { put("url", "https://web.test/article") }, env)
            assertTrue(fetch.isError)
            assertEquals(app.getString(R.string.web_fetch_rate_limited_error), fetch.text)

            local.server.enqueue(MockResponse.Builder().code(429).build())
            val search = tools.getValue("web_search").call(buildJsonObject { put("query", "example") }, env)
            assertTrue(search.isError)
            assertEquals(app.getString(R.string.web_rate_limited_error), search.text)
            assertEquals(2, local.server.requestCount)
        }
    }
}
