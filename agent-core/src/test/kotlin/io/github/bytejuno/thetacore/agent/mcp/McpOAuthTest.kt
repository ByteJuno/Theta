package io.github.bytejuno.thetacore.agent.mcp

import kotlinx.coroutines.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

class McpOAuthTest {
    private fun response(body: String) = MockResponse.Builder().body(body).build()
    private fun protocol() = McpOAuth(oauthTransport.newBuilder().dns(okhttp3.Dns.SYSTEM)
        .callTimeout(3, TimeUnit.SECONDS).build(), { it.toHttpUrl() }, System::currentTimeMillis)

    @Test fun discoveredPkceRegistrationExchangeRotationAndLoginRequired() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val root = server.url("/").toString().trimEnd('/')
            val resource = "$root/mcp"
            server.enqueue(MockResponse.Builder().code(401)
                .addHeader("WWW-Authenticate", """Bearer resource_metadata="$root/custom", scope="tools"""".trimIndent()).build())
            server.enqueue(response("""{"resource":"$resource","authorization_servers":["$root/as"]}"""))
            server.enqueue(response("""{"issuer":"$root/as","authorization_endpoint":"$root/auth","token_endpoint":"$root/token",
                "registration_endpoint":"$root/register","code_challenge_methods_supported":["S256"]}"""))
            server.enqueue(response("""{"client_id":"registered"}"""))
            val protocol = protocol()
            val auth = protocol.begin("connection", resource, "")
            fun request() = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/mcp", request().url.encodedPath)
            assertEquals("/custom", request().url.encodedPath)
            assertEquals("/.well-known/oauth-authorization-server/as", request().url.encodedPath)
            val registration = request()
            assertEquals("/register", registration.url.encodedPath)
            assertTrue(registration.body!!.utf8().contains(MCP_OAUTH_REDIRECT))
            val browser = auth.browserUrl.toHttpUrl()
            assertEquals("tools", browser.queryParameter("scope"))
            assertEquals("registered", browser.queryParameter("client_id"))
            assertEquals(resource, browser.queryParameter("resource"))
            assertEquals(auth.pending.state, browser.queryParameter("state"))
            assertEquals("S256", browser.queryParameter("code_challenge_method"))
            assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(auth.pending.verifier.toByteArray(Charsets.US_ASCII))), browser.queryParameter("code_challenge"))
            assertThrows(IllegalArgumentException::class.java) { protocol.exchange(auth.pending, "other", "code", null) }
            assertThrows(IllegalArgumentException::class.java) { protocol.exchange(auth.pending, auth.pending.state, "code", "other") }
            assertEquals(4, server.requestCount)
            server.enqueue(response("""{"token_type":"Bearer","access_token":"expired","refresh_token":"first","expires_in":0}"""))
            var grant: McpGrant? = protocol.exchange(auth.pending, auth.pending.state, "code", null)
            val form = request().body!!.utf8()
            assertTrue("code_verifier=" + auth.pending.verifier in form)
            assertTrue("grant_type=authorization_code" in form)
            val tokens = McpRefreshingTokens(protocol, { grant }, { _, next -> grant = next })
            server.enqueue(response("""{"token_type":"Bearer","access_token":"fresh","refresh_token":"second"}"""))
            val callers = List(12) { async(Dispatchers.Default) { tokens.access() } }
            assertEquals(List(12) { "fresh" }, callers.awaitAll())
            assertTrue("refresh_token=first" in request().body!!.utf8())
            assertEquals(6, server.requestCount)
            server.enqueue(MockResponse.Builder().code(400).body("""{"error":"invalid_grant"}""").build())
            for (n in 0..1) {
                try { tokens.access("fresh"); fail("Login required") } catch (_: McpLoginRequired) { }
            }
            assertNull(grant)
            assertTrue("refresh_token=second" in request().body!!.utf8())
            assertEquals(7, server.requestCount)
        }
    }

    @Test fun rootResourceRetainsItsExactIdentifierThroughoutLoginAndRefresh() {
        MockWebServer().use { server ->
            server.start()
            val identifier = server.url("/").toString().removeSuffix("/")
            val target = server.url("/mcp").toString()
            server.enqueue(response("""{"resource":"$identifier","authorization_servers":["$identifier"]}"""))
            server.enqueue(response("""{"issuer":"$identifier","authorization_endpoint":"$identifier/auth",
                "token_endpoint":"$identifier/token","code_challenge_methods_supported":["S256"]}"""))
            val protocol = protocol()
            val auth = protocol.begin("one", target, "client", protocol.discover(target, emptyMap()))
            assertEquals(identifier, auth.browserUrl.toHttpUrl().queryParameter("resource"))
            repeat(2) { requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            repeat(2) {
                server.enqueue(response("""{"access_token":"access","refresh_token":"refresh","token_type":"Bearer"}"""))
            }
            protocol.refresh(protocol.exchange(auth.pending, auth.pending.state, "code", null))
            repeat(2) {
                val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                val form = request.url.newBuilder().encodedQuery(request.body!!.utf8()).build()
                assertEquals(identifier, form.queryParameter("resource"))
            }
        }
    }

    @Test fun transientRefreshFailurePreservesGrantForNextCall() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val endpoint = server.url("/token").toString()
            val expired = McpGrant(endpoint, endpoint, "client", "resource", "old", "first", 0)
            var grant: McpGrant? = expired
            val tokens = McpRefreshingTokens(protocol(), { grant }, { _, next -> grant = next })
            server.enqueue(MockResponse.Builder().code(503).build())
            try { tokens.access(); fail("Refresh failed") }
            catch (failure: java.io.IOException) { assertFalse(failure is McpLoginRequired) }
            assertSame(expired, grant)
            assertEquals(1, server.requestCount)
            server.enqueue(response("""{"access_token":"new","token_type":"Bearer"}"""))
            assertEquals("new", tokens.access())
            assertEquals("first", grant!!.refresh)
            repeat(2) { assertTrue("refresh_token=first" in server.takeRequest(1, TimeUnit.SECONDS)!!.body!!.utf8()) }
        }
    }

    @Test fun oidcDiscoveryUsesPathVariantsAndChecksIssuerAndPkce() {
        MockWebServer().use { server ->
            server.start()
            val resource = server.url("/mcp").toString()
            val issuer = server.url("/as").toString()
            fun discover(returnedIssuer: String, method: String, appended: Boolean): McpOAuthMetadata {
                server.enqueue(response("""{"resource":"$resource","authorization_servers":["$issuer"]}"""))
                server.enqueue(MockResponse.Builder().code(404).build())
                if (appended) server.enqueue(MockResponse.Builder().code(404).build())
                server.enqueue(response("""{"issuer":"$returnedIssuer","code_challenge_methods_supported":["$method"]}"""))
                return protocol().discover(resource, emptyMap())
            }
            assertEquals(issuer, discover(issuer, "S256", true).issuer)
            val paths = List(4) { server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath }
            assertEquals(listOf("/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-authorization-server/as",
                "/.well-known/openid-configuration/as", "/as/.well-known/openid-configuration"), paths)
            assertThrows(IllegalArgumentException::class.java) { discover("$issuer/other", "S256", false) }
            assertThrows(IllegalArgumentException::class.java) { discover(issuer, "plain", false) }
        }
    }

    @Test fun unauthorizedToolCallRotatesGrantButNeverReplays() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val target = server.url("/mcp")
            val endpoint = server.url("/token").toString()
            var grant: McpGrant? = McpGrant(endpoint, endpoint, "client", target.toString(), "old", "refresh", Long.MAX_VALUE)
            val tokens = McpRefreshingTokens(protocol(), { grant }, { _, next -> grant = next })
            server.enqueue(MockResponse.Builder().code(401).build())
            server.enqueue(response("""{"access_token":"replacement","token_type":"Bearer"}"""))
            server.enqueue(MockResponse.Builder().code(500).build())
            val transport = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(target).build())
            }.build()
            val client = McpClient(McpEndpoint("https://resource.example/mcp", oauth = tokens), transport)
            try { client.call("write", kotlinx.serialization.json.buildJsonObject {}, "call") { _, _ -> }; fail() }
            catch (denied: McpException) { assertEquals(401, denied.httpStatus) }
            assertEquals("replacement", grant?.access)
            assertEquals(2, server.requestCount)
            assertEquals("tools/call", server.takeRequest(1, TimeUnit.SECONDS)?.headers?.get("Mcp-Method"))
            assertEquals("/token", server.takeRequest(1, TimeUnit.SECONDS)?.url?.encodedPath)
        }
    }

    @Test fun repeatedUnauthorizedRetriesOnceThenClearsTheGrant() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val target = server.url("/mcp")
            val tokenEndpoint = server.url("/token").toString()
            var grant: McpGrant? = McpGrant(tokenEndpoint, tokenEndpoint, "client", target.toString(), "old", "refresh", Long.MAX_VALUE)
            val tokens = McpRefreshingTokens(protocol(), { grant }, { _, next -> grant = next })
            server.enqueue(MockResponse.Builder().code(401).build())
            server.enqueue(response("""{"access_token":"replacement","token_type":"Bearer"}"""))
            server.enqueue(MockResponse.Builder().code(401).build())
            val transport = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(target).build())
            }.build()
            val client = McpClient(McpEndpoint("https://resource.example/mcp", oauth = tokens), transport)
            try { client.listTools(); fail("Second 401 must stop") }
            catch (denied: McpException) { assertEquals(401, denied.httpStatus) }
            assertNull(grant)
            assertEquals(3, server.requestCount)
            val calls = List(3) { requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            assertEquals(listOf("/mcp", "/token", "/mcp"), calls.map { it.url.encodedPath })
            assertEquals(listOf("Bearer old", null, "Bearer replacement"), calls.map { it.headers["Authorization"] })
        }
    }

    @Test fun tokenEndpointRedirectNeverForwardsCredentials() {
        MockWebServer().use { issuer -> MockWebServer().use { other ->
            issuer.start(); other.start()
            val redirect = other.url("/token").newBuilder().host("127.0.0.1").build()
            issuer.enqueue(MockResponse.Builder().code(307).addHeader("Location", redirect).build())
            val grant = McpGrant("issuer", issuer.url("/token").toString(), "client", "resource", "old", "secret", 0)
            assertThrows(java.io.IOException::class.java) { protocol().refresh(grant) }
            assertEquals(1, issuer.requestCount)
            assertEquals(0, other.requestCount)
        } }
        for (invalid in listOf("http://example.com/mcp", "https://localhost/", "https://127.0.0.1/", "https://[::1]/")) {
            assertThrows(IllegalArgumentException::class.java) { oauthUrl(invalid) }
        }
    }
}
