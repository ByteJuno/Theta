package io.github.bytejuno.thetacore.provider

import android.app.Application
import io.github.bytejuno.thetacore.agent.transport.ModelTransport
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.io.File
import java.util.Base64
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ChatGptPlanTest {
    @Test fun selectedEffortSurvivesPlanRefreshAndQuickRoutesNeverChangeIt() {
        val plan = PlanProvider("test-registration", "Test",
            listOf(EnabledModel("o3-mini", reasoningLevels = listOf("low", "high")))) { error("no network") }
        val registry = PluginModelProviderRegistry({ emptyList() })
        registry.setPlans(listOf(plan))
        val ref = ModelRef(plan.id, "o3-mini")
        registry.updateReasoningLevel(ref, "high")
        registry.setPlans(listOf(plan))
        val base = registry.mergeCatalog(ProviderCatalog(bindings = ModelBindings(ref)))
        assertEquals("high", base.availableChatModel()?.parameters?.reasoningLevel)
        val route = requireNotNull(QuickModelChoice(effort = "low").catalog(base).quickRoute())
        assertEquals("low", requireNotNull(registry.snapshotForQuickRun(route)).settings.parameters.reasoningLevel)
        val default = requireNotNull(QuickModelChoice(effort = null).catalog(base).quickRoute())
        assertNull(requireNotNull(registry.snapshotForQuickRun(default)).settings.parameters.reasoningLevel)
        assertEquals("high", requireNotNull(registry.snapshotForModel(ref)).settings.parameters.reasoningLevel)
        registry.setPlans(emptyList())
        assertNull(registry.snapshotForQuickRun(route))
    }

    @get:Rule val folder = TemporaryFolder()
    private val redirect = "http://127.0.0.1:1455/auth/callback"
    private val start = PlanAttempt(redirect, null)
    private val client = "oaiapp_test"

    @Test fun firstAndReturningAuthorization() {
        val url = start.authorization("urn:uuid:host")
        assertEquals("auth.openai.com", url.host)
        assertEquals("Theta", url.queryParameter("agent_name_hint"))
        assertEquals("dynamic_agent_client", url.queryParameter("client_id"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(redirect, url.queryParameter("redirect_uri"))
        assertFalse(url.toString().contains(start.verifier))
        val next = PlanAttempt(redirect, client)
        assertNotEquals(start.state, next.state)
        assertNotEquals(start.nonce, next.nonce)
        assertNull(next.authorization("host").queryParameter("agent_name_hint"))
        val query = "/auth/callback?state=" + next.state + "&code=accepted"
        assertEquals(client, next.callback(query)?.client)
        assertThrows(IllegalArgumentException::class.java) { next.callback("$query&client_id=other") }
    }

    @Test fun invalidCallbacksDoNotStartAnExchange() {
        val path = "/auth/callback?state=" + start.state
        assertNull(start.callback("/auth/callback?state=other&code=x"))
        assertNull(start.callback("$path&state=other&code=x"))
        assertNull(start.callback(path.replace("/auth/", "/")))
        assertThrows(PlanDenied::class.java) { start.callback("$path&error=access_denied&code=x") }
        assertThrows(IllegalArgumentException::class.java) { start.callback("$path&code=x") }
        assertThrows(IllegalArgumentException::class.java) { start.callback("$path&code=x&client_id=dynamic_agent_client") }
        assertEquals("one+two", start.callback("$path&code=one%2Btwo&client_id=$client")?.code)
    }

    @Test fun toolsStayInInputAndCustomFieldsNeverLeaveTheApp() {
        val json = JSONObject(planRequest("""{"model":"m","stream":true,"store":false,"temperature":1,"top_p":0.4,
            "max_output_tokens":44,"input":[{"role":"user","content":"hello"}],"tools":[{"type":"function","name":"read"}],
            "extra":"ignored","instructions":"hello"}"""))
        assertEquals("hello", json.getString("instructions"))
        val input = json.getJSONArray("input")
        assertEquals("additional_tools", input.getJSONObject(0).getString("type"))
        assertEquals("read", input.getJSONObject(0).getJSONArray("tools").getJSONObject(0).getString("name"))
        assertEquals("user", input.getJSONObject(1).getString("role"))
        for (k in listOf("tools", "temperature", "top_p", "max_output_tokens", "extra")) assertFalse(json.has(k))
        val transport = planTransport(ModelTransport { _, _, _ -> fail("unexpected request"); emptyFlow() })
        assertThrows(IllegalArgumentException::class.java) { transport.exchange("https://example.com", "{}", "test") }
        assertThrows(IllegalArgumentException::class.java) { planRequest("""{"input":[],"stream":true,"store":true}""") }
    }

    @Test fun signOutClosesAnInFlightStreamAndPreventsLateCollection(): Unit = runBlocking {
        val streams = PlanStreams()
        val opened = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val guarded = streams.guard(kotlinx.coroutines.flow.flow<Int> {
            try {
                opened.complete(Unit)
                awaitCancellation()
            } finally {
                done.complete(Unit)
            }
        })
        withTimeout(5000) {
            val collector = launch { guarded.collect {} }
            opened.await()
            streams.close()
            done.await()
            collector.join()
        }
        assertTrue(runCatching { guarded.collect {} }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun cancellationStopsLocalCallbackListener(): Unit = runBlocking {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val started = CompletableDeferred<Unit>()
            val waiter = launch(Dispatchers.IO) {
                started.complete(Unit)
                start.await(server)
            }
            started.await()
            withTimeout(5000) { waiter.cancelAndJoin() }
            assertTrue(waiter.isCancelled)
        }
    }

    @Test fun catalogFollowsVisibilityOrderingAndUsesTheSlug() {
        val rows = JSONArray("""[{"visibility":"list","slug":"b","display_name":"Model B"},
            {"visibility":"hidden","slug":"c"},{"visibility":"list","slug":"a"},
            {"visibility":"list","slug":"b"},{"visibility":"list","slug":null}]""")
        val models = planModels(rows)
        assertEquals(listOf("b", "a"), models.map { it.modelId })
        assertEquals("Model B", models.first().label)
        assertTrue(models.all { it.chat && !it.image })
    }

    @Test fun twoAccountsWithTheSameModelHaveSeparateRoutes(): Unit = runBlocking {
        val registry = PluginModelProviderRegistry({ emptyList() })
        val models = listOf(EnabledModel("m"))
        val a = PlanProvider("alpha", "First", models) { "a" }
        val b = PlanProvider("beta", "Second", models) { "b" }
        registry.setPlans(listOf(a, b))
        val selected = ModelRef(a.id, "m")
        registry.selectPluginModel(selected)
        registry.refresh()
        assertEquals("a", registry.snapshotForActiveChat { error("fallback") }.target().credentials.accessToken())
        assertEquals("b", registry.snapshotForModel(ModelRef(b.id, "m"))?.target()?.credentials?.accessToken())
        registry.setPlans(listOf(b))
        assertNull(registry.snapshotForModel(selected))
        assertTrue(runCatching { registry.snapshotForActiveChat { error("fallback") } }.exceptionOrNull() is ProviderSettingsException)
    }

    private fun encode(data: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
    private val pair by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
    private fun identity(subject: String, nonce: String): String {
        val header = JSONObject().put("kid", "demo").put("alg", "RS256")
        val payload = JSONObject().put("iss", PLAN_ISSUER).put("aud", client).put("nonce", nonce)
            .put("exp", 5000).put("iat", 1000).put("sub", subject)
        val unsigned = encode(header.toString().toByteArray()) + "." + encode(payload.toString().toByteArray())
        return unsigned + "." + encode(Signature.getInstance("SHA256withRSA").run {
            initSign(pair.private)
            update(unsigned.toByteArray())
            sign()
        })
    }

    private fun keys(): JSONObject {
        val public = pair.public as RSAPublicKey
        val jwk = JSONObject().put("kid", "demo").put("kty", "RSA").put("alg", "RS256")
            .put("n", encode(public.modulus.toByteArray())).put("e", encode(public.publicExponent.toByteArray()))
        return JSONObject().put("keys", JSONArray().put(jwk))
    }

    @Test fun signedIdentityRequiresCorrectAudienceNonceAndExpiry() {
        val jwt = identity("subject", start.nonce)
        assertEquals("subject", verifyPlanIdentity(jwt, keys(), client, start.nonce, 1200))
        for (check in listOf<() -> String>(
            { verifyPlanIdentity(jwt, keys(), "other", start.nonce, 1200) },
            { verifyPlanIdentity(jwt, keys(), client, "wrong", 1200) },
            { verifyPlanIdentity(jwt, keys(), client, start.nonce, 5000) },
            { verifyPlanIdentity(jwt, JSONObject().put("keys", JSONArray()), client, start.nonce, 1200) },
        )) assertTrue(runCatching(check).isFailure)
    }

    @Test fun planHintOnlyAppliesToAnAvailableSubscriptionModel() {
        val plan = PlanProvider("test", "ChatGPT", listOf(EnabledModel("Alpha"))) { error("no network") }
        val connection = plan.configured.connection
        fun shows(source: ProviderConnection = connection, model: EnabledModel = EnabledModel("Alpha")) =
            ProviderCatalog(listOf(ConfiguredProvider(source, listOf(model))),
                ModelBindings(ModelRef(source.providerId, "Alpha"))).usesChatGptPlan()
        assertTrue(shows())
        assertFalse(shows(connection.copy(enabled = false)))
        assertFalse(shows(connection.copy(protocol = "openai-responses", noAuth = false)))
        assertFalse(shows(connection.copy(baseUrl = "https://example.invalid")))
        assertFalse(shows(connection.copy(providerId = "other")))
        assertFalse(shows(model = EnabledModel("Alpha", chat = false, image = true)))
        assertFalse(shows(model = EnabledModel("Beta")))
    }

    @Test fun failedRenewalKeepsTransientErrorsAndDropsRejectedGrant(): Unit = runBlocking {
        val store = PlanStore(File(folder.root, "expiry"),
            AesGcmSecretCipher("test") { SecretKeySpec(ByteArray(32) { 13 }, "AES") })
        val root = store.read()
        root.getJSONArray("accounts").put(JSONObject().put("id", "local").put("client", client)
            .put("sub", "stable").put("session", "s").put("access", "old").put("refresh", "renew")
            .put("expiry", 50).put("models", JSONArray("""[{"slug":"m","visibility":"list"}]""")))
        store.save(root)
        var status = 503
        val registry = PluginModelProviderRegistry({ emptyList() })
        val sessions = ChatGptSessions(store, PlanHttp { _, _, _ -> throw PlanHttpFailure(status) }, registry::setPlans)
        sessions.load()
        val ref = ModelRef(planProviderId("local"), "m")
        val credentials = requireNotNull(registry.snapshotForModel(ref)).target().credentials
        assertTrue(runCatching { credentials.accessToken() }.isFailure)
        assertTrue(sessions.accounts.value.single().signedIn)
        status = 400
        assertTrue(runCatching { credentials.accessToken() }.isFailure)
        assertFalse(sessions.accounts.value.single().signedIn)
        assertNull(registry.snapshotForModel(ref))
        assertFalse(store.read().toString().contains("renew"))
    }

    @Test fun sessionsPersistRotateAndInvalidateOldSnapshots(): Unit = runBlocking {
        val file = File(folder.root, "sessions")
        val store = PlanStore(file, AesGcmSecretCipher("test") { SecretKeySpec(ByteArray(32) { 11 }, "AES") })
        val root = store.read()
        store.save(root)
        val host = root.getString("host")
        val registry = PluginModelProviderRegistry({ emptyList() })
        var now = 1200L
        var refreshes = 0
        var revoked = false
        var nonce = start.nonce
        var sub = "subject"
        var permitted = false
        var offline = false
        val remote = PlanHttp { url, fields, bearer ->
            when (url) {
                "$PLAN_ISSUER/api/accounts/oauth/token" -> {
                    requireNotNull(fields)
                    assertEquals(client, fields["client_id"])
                    val reply = JSONObject().put("token_type", "Bearer").put("expires_in", 120)
                    if (fields["grant_type"] == "refresh_token") {
                        refreshes++
                        assertEquals("test-renew", fields["refresh_token"])
                        reply.put("refresh_token", "test-rotated").put("access_token", "test-fresh")
                    } else {
                        assertEquals(redirect, fields["redirect_uri"])
                        reply.put("scope", if (permitted) "openid resource.invoke $PLAN_SCOPE" else "openid")
                            .put("id_token", identity(sub, nonce)).put("access_token", "test-first")
                            .put("refresh_token", "test-renew")
                    }
                }
                "$PLAN_ISSUER/.well-known/jwks.json" -> keys()
                "$PLAN_API/models" -> {
                    if (offline) throw PlanHttpFailure(503)
                    assertEquals("test-first", bearer)
                    JSONObject("""{"models":[{"slug":"m","visibility":"list"}]}""")
                }
                "$PLAN_ISSUER/api/accounts/oauth/revoke" -> {
                    assertEquals("test-rotated", fields?.get("token"))
                    revoked = true
                    JSONObject()
                }
                else -> error("unexpected endpoint")
            }
        }
        val sessions = ChatGptSessions(store, remote, registry::setPlans) { now }
        val grant = PlanGrant("test-code", client)
        assertTrue(runCatching { sessions.complete(null, host, start, grant) }.exceptionOrNull() is PlanDenied)
        assertTrue(sessions.accounts.value.isEmpty())
        permitted = true
        sessions.complete(null, host, start, grant)
        assertFalse(file.readText().contains("test-first"))
        val id = sessions.accounts.value.single().id
        val ref = ModelRef(planProviderId(id), "m")
        registry.selectPluginModel(ref)
        registry.refresh()
        val saved = requireNotNull(registry.snapshotForModel(ref))
        assertEquals(PLAN_API, saved.settings.baseUrl)
        val credentials = saved.target().credentials
        assertEquals("test-first", credentials.accessToken())
        offline = true
        assertTrue(runCatching { sessions.refreshModels(id) }.exceptionOrNull() is PlanCatalogFailure)
        assertEquals(1, sessions.accounts.value.single().count)
        assertNotNull(registry.snapshotForModel(ref))
        offline = false
        val again = PlanAttempt(redirect, client)
        nonce = again.nonce
        sub = "other"
        assertTrue(runCatching { sessions.complete(id, host, again, grant) }.isFailure)
        now += 100
        val refreshed = List(5) { async(Dispatchers.IO) { credentials.accessToken() } }.awaitAll()
        assertEquals(setOf("test-fresh"), refreshed.toSet())
        assertEquals(1, refreshes)
        val second = ChatGptSessions(store, remote, registry::setPlans) { now }
        second.load()
        assertEquals(id, second.accounts.value.single().id)
        assertTrue(second.signOut(id))
        assertTrue(revoked)
        assertFalse(second.accounts.value.single().signedIn)
        assertTrue(runCatching { second.complete(id, host, again, grant, "stale") }.isFailure)
        assertNull(registry.snapshotForModel(ref))
        assertTrue(runCatching { credentials.accessToken() }.isFailure)
        assertEquals(host, store.read().getString("host"))
        assertFalse(store.read().toString().contains("test-rotated"))
    }
}
