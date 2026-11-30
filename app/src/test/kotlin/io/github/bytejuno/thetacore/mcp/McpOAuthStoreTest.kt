package io.github.bytejuno.thetacore.mcp

import io.github.bytejuno.thetacore.agent.mcp.*
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import javax.crypto.KeyGenerator

class McpOAuthStoreTest {
    @Test fun reloginKeepsActiveConnectionUntilSuccessfulExchange() = runBlocking {
        val dir = Files.createTempDirectory("theta-relogin").toFile()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
            val oldUrl = "https://old.example/mcp"
            val newUrl = "https://new.example/mcp"
            val old = McpGrant(oldUrl, oldUrl, "old-client", oldUrl, "old-access", "old-refresh", Long.MAX_VALUE)
            store.save(McpConnection("one", "Old", oldUrl, true, oauthClient = old.clientId, grant = old))
            val flow = object : McpOAuthProtocol by McpOAuth() {
                var attempt = 0
                override fun begin(id: String, resource: String, suppliedId: String, discovered: McpOAuthMetadata?): McpAuthorization {
                    val state = "$id." + ++attempt
                    return McpAuthorization(state, McpLogin(state, "verifier", resource, resource, suppliedId,
                        resource, Long.MAX_VALUE, false))
                }
                override fun exchange(login: McpLogin, state: String, code: String, issuer: String?): McpGrant {
                    check(code == "accepted")
                    return McpGrant(login.issuer, login.endpoint, login.clientId, login.resource, "new-access", "new-refresh", Long.MAX_VALUE)
                }
            }
            val manager = McpManager(store, owner, flow)
            suspend fun begin() = manager.beginLogin("one", "New", newUrl, "new-client")
            fun activeIsOld() {
                val current = store.read().single()
                assertEquals(oldUrl, current.url)
                assertEquals("old-client", current.oauthClient)
                assertEquals("old-refresh", current.grant!!.refresh)
            }
            for (code in listOf(null, "denied")) {
                val state = begin()
                activeIsOld()
                assertEquals(state, store.read().single().login!!.state)
                try { manager.finishLogin(state, code, null); fail("Callback must fail") }
                catch (_: IllegalArgumentException) { }
                catch (_: IllegalStateException) { }
                activeIsOld()
                assertNull(store.read().single().login)
            }
            val obsolete = begin()
            val latest = begin()
            try { manager.finishLogin(obsolete, "accepted", null); fail("Superseded callback") }
            catch (_: IllegalStateException) { }
            assertEquals(latest, store.read().single().login!!.state)
            McpManager(store, owner, flow).finishLogin(latest, "accepted", null)
            val current = store.read().single()
            assertEquals(newUrl, current.url)
            assertEquals("New", current.name)
            assertEquals("new-client", current.oauthClient)
            assertEquals("new-refresh", current.grant!!.refresh)
            assertNull(current.login)
            assertNull(current.loginTarget)
        } finally { owner.cancel(); dir.deleteRecursively() }
    }

    @Test fun pendingStateSurvivesReopenAndLogoutClearsEncryptedGrant() = runBlocking {
        val dir = Files.createTempDirectory("theta-mcp-login").toFile()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val cipher = AesGcmSecretCipher("mcp") { key }
            val store = McpConnectionStore(dir, cipher)
            val url = "https://example.com/mcp"
            val pending = McpLogin("one.nonce", "test-verifier", url, url, "client", url, Long.MAX_VALUE, false)
            val record = McpConnection("one", "Example", url, false, oauthClient = "client", login = pending)
            store.save(record)
            val reopened = McpConnectionStore(dir, cipher)
            val manager = McpManager(reopened, owner)
            suspend fun reject(state: String) {
                try { manager.finishLogin(state, null, null); fail("Rejected callback expected") }
                catch (_: IllegalStateException) { }
                catch (_: IllegalArgumentException) { }
                catch (_: NoSuchElementException) { }
            }
            reject("one.wrong"); reject("two.nonce")
            assertEquals("test-verifier", reopened.read().single().login!!.verifier)
            reject("one.nonce")
            assertNull(reopened.read().single().login)
            reject("one.nonce")
            val grant = McpGrant(url, url, "client", url, "access-secret", "refresh-secret", Long.MAX_VALUE)
            reopened.save(record.authorization(grant, null))
            val ciphertext = dir.resolve("mcp-connections.bin").readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(ciphertext.contains("access-secret"))
            assertFalse(ciphertext.contains("refresh-secret"))
            assertEquals("refresh-secret", store.read().single().grant!!.refresh)
            manager.logout("one")
            assertNull(store.read().single().grant)
            assertNull(store.read().single().login)
            assertEquals("login_required", manager.connections.value.single().state)
        } finally { owner.cancel(); dir.deleteRecursively() }
    }
}
