package io.github.bytejuno.thetacore.provider

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

internal const val PLAN_USAGE_URL = "https://chatgpt.com/settings/usage"
internal const val PLAN_API = "https://api.openai.com/v1"
internal const val PLAN_ISSUER = "https://auth.openai.com"
internal const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
private const val REGISTRATION = "dynamic_agent_client"
private const val CALLBACK = "/auth/callback"

private fun encoded(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
private fun randomValue() = encoded(ByteArray(32).also { SecureRandom().nextBytes(it) })
private fun decode(text: String) = Base64.getUrlDecoder().decode(text)
internal class PlanGrant(val code: String, val client: String)
internal class PlanDenied : Exception()

/** One attempt owns one loopback socket. Nothing from the URL goes to logs or the HTTP response. */
internal class PlanAttempt(val redirect: String, private val priorClient: String?) {
    val verifier = randomValue()
    val state = randomValue()
    val nonce = randomValue()

    fun authorization(hostId: String) = "$PLAN_ISSUER/api/accounts/authorize".toHttpUrl().newBuilder().apply {
        addQueryParameter("client_id", priorClient ?: REGISTRATION)
        if (priorClient == null) addQueryParameter("agent_name_hint", "Theta")
        addQueryParameter("ext_agent_host_id", hostId)
        addQueryParameter("response_type", "code")
        addQueryParameter("redirect_uri", redirect)
        addQueryParameter("scope", "openid profile email offline_access resource.invoke $PLAN_SCOPE")
        addQueryParameter("resource", PLAN_API)
        addQueryParameter("state", state)
        addQueryParameter("nonce", nonce)
        addQueryParameter("code_challenge_method", "S256")
        addQueryParameter("code_challenge", encoded(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
    }.build()

    fun callback(target: String): PlanGrant? {
        if (!target.startsWith("$CALLBACK?") || '#' in target || target.length > 8192) return null
        val url = (redirect.substringBefore(CALLBACK) + target).toHttpUrl()
        if (url.queryParameterValues("state") != listOf(state)) return null
        if ("error" in url.queryParameterNames) throw PlanDenied()
        val code = url.queryParameterValues("code").singleOrNull()
        val client = if ("client_id" in url.queryParameterNames)
            url.queryParameterValues("client_id").singleOrNull() else priorClient
        require(!code.isNullOrBlank() && !client.isNullOrBlank() && client != REGISTRATION)
        require(client.matches(Regex("[a-zA-Z0-9._-]{1,256}")) && (priorClient == null || priorClient == client))
        return PlanGrant(code, client)
    }

    private suspend fun receive(socket: Socket): PlanGrant? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500)
        socket.soTimeout = 1200
        val input = socket.getInputStream().buffered()
        val bytes = ByteArrayOutputStream()
        while (true) {
            currentCoroutineContext().ensureActive()
            if (bytes.size() >= 8192 || System.nanoTime() - deadline >= 0) return null
            val b = input.read()
            if (b == -1) return null
            if (b == 10) break
            bytes.write(b)
        }
        val parts = bytes.toString("US-ASCII").trimEnd().split(' ')
        if (parts.size != 3 || parts[0] != "GET" || !parts[2].startsWith("HTTP/1.")) return null
        val grant = runCatching { callback(parts[1]) }
        val status = if (grant.getOrNull() != null) "200 OK" else "400 Bad Request"
        try {
            socket.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n" +
                "Return to Theta.").toByteArray())
        } catch (_: IOException) {
            // A browser disconnect after a valid callback must not lose the grant.
        }
        return grant.getOrThrow()
    }

    suspend fun await(server: ServerSocket): PlanGrant {
        server.soTimeout = 350
        while (true) {
            currentCoroutineContext().ensureActive()
            try { server.accept().use { receive(it)?.let { grant -> return grant } } }
            catch (_: SocketTimeoutException) { /* Recheck cancellation. */ }
            catch (e: IOException) { if (server.isClosed) throw e }
        }
    }
}

/** One live loopback listener. Never persist this page or expose its address in Compose text. */
internal class PlanLoginPage(private val address: String, private val waiting: Job) {
    fun open(launch: (String) -> Unit) {
        if (waiting.isActive) launch(address)
    }
}

internal suspend fun authorizePlan(host: String, client: String?, launch: (PlanLoginPage) -> Unit) =
    withContext(Dispatchers.IO) {
        withTimeout(300_000L) {
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
                val attempt = PlanAttempt("http://127.0.0.1:${server.localPort}$CALLBACK", client)
                val page = PlanLoginPage(attempt.authorization(host).toString(), currentCoroutineContext().job)
                withContext(Dispatchers.Main) { launch(page) }
                attempt to attempt.await(server)
            }
        }
    }

internal fun verifyPlanIdentity(jwt: String, keys: JSONObject, client: String, nonce: String?, now: Long): String {
    require(jwt.length <= 32768)
    val parts = jwt.split('.', limit = 4)
    require(parts.size == 3)
    val header = JSONObject(String(decode(parts[0]), Charsets.UTF_8))
    require(header.getString("alg") == "RS256" && !header.has("crit"))
    val kid = (header.get("kid") as String).also { require(it.isNotBlank()) }
    val jwks = keys.getJSONArray("keys")
    val key = (0 until jwks.length()).map { jwks.getJSONObject(it) }.single {
        it.optString("kid") == kid && it.optString("kty") == "RSA" &&
            it.optString("use", "sig") == "sig" && it.optString("alg", "RS256") == "RS256"
    }
    val modulus = BigInteger(1, decode(key.getString("n")))
    require(modulus.bitLength() in 2048..8192)
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(
        RSAPublicKeySpec(modulus, BigInteger(1, decode(key.getString("e")))))
    require(Signature.getInstance("SHA256withRSA").run {
        initVerify(publicKey)
        update((parts[0] + "." + parts[1]).toByteArray(Charsets.US_ASCII))
        verify(decode(parts[2]))
    })
    val claims = JSONObject(String(decode(parts[1]), Charsets.UTF_8))
    require(claims.getString("iss") == PLAN_ISSUER && claims.getLong("exp") > now)
    require(claims.optLong("nbf", 0) <= now && claims.optLong("iat", now) <= now + 60)
    val audiences = claims.optJSONArray("aud")
    if (audiences == null) require(claims.getString("aud") == client)
    else {
        require((0 until audiences.length()).any { audiences.getString(it) == client })
        if (audiences.length() > 1) require(claims.getString("azp") == client)
    }
    if (claims.has("azp")) require(claims.getString("azp") == client)
    if (nonce != null) require(claims.getString("nonce") == nonce)
    return (claims.get("sub") as String).also { require(it.isNotBlank() && it.length <= 512) }
}
