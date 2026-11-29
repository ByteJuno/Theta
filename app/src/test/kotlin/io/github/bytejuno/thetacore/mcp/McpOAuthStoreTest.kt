package io.github.bytejuno.thetacore.mcp

import io.github.bytejuno.thetacore.agent.mcp.*
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import javax.crypto.KeyGenerator

class McpOAuthStoreTest {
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
