package io.github.bytejuno.thetacore.agent.mcp

import io.github.bytejuno.thetacore.agent.provider.openai.PublicImageDns
import io.github.bytejuno.thetacore.agent.provider.openai.publicImageAddress
import io.github.bytejuno.thetacore.agent.transport.SharedHttpClient
import kotlinx.serialization.Serializable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

const val MCP_OAUTH_REDIRECT = "thetacore-oauth://mcp/callback"

@Serializable
class McpGrant(val issuer: String, val endpoint: String, val clientId: String, val resource: String,
    val access: String, val refresh: String?, val expires: Long)

@Serializable
class McpLogin(val state: String, val verifier: String, val issuer: String, val endpoint: String,
    val clientId: String, val resource: String, val expires: Long, val requireIssuer: Boolean)

class McpAuthorization(val browserUrl: String, val pending: McpLogin)
class McpOAuthMetadata internal constructor(val canonical: String, val issuer: String, val server: JsonObject, val scope: String?)
class McpLoginRequired : IOException("MCP authorization required")
interface McpOAuthProtocol {
    fun discover(resource: String, hint: Map<String?, String>? = null): McpOAuthMetadata
    fun begin(id: String, resource: String, suppliedId: String, discovered: McpOAuthMetadata? = null): McpAuthorization
    fun exchange(login: McpLogin, state: String, code: String, issuer: String?): McpGrant
    fun refresh(grant: McpGrant): McpGrant
}
interface McpTokenSource {
    suspend fun access(rejected: String? = null): String
    suspend fun invalidate(rejected: String)
}

/** One instance per live connection, shared by directory, tool and notification clients. */
class McpRefreshingTokens(private val protocol: McpOAuthProtocol, private val read: suspend () -> McpGrant?,
    private val replace: suspend (String, McpGrant?) -> Unit, private val lock: Mutex = Mutex()) : McpTokenSource {
    override suspend fun access(rejected: String?): String = withContext(Dispatchers.IO) { lock.withLock {
        val current = read() ?: throw McpLoginRequired()
        if (current.expires > System.currentTimeMillis() && rejected != current.access) return@withLock current.access
        val refreshed = try { protocol.refresh(current) }
            catch (invalid: McpLoginRequired) {
                withContext(NonCancellable) { replace(current.access, null) }
                throw invalid
            }
        // The server may already have invalidated the old refresh token. Finish the
        // conditional save even if the initiating directory request was superseded.
        withContext(NonCancellable) { replace(current.access, refreshed) }
        refreshed.access
    } }
    override suspend fun invalidate(rejected: String) = withContext(Dispatchers.IO) { lock.withLock {
        if (read()?.access == rejected) replace(rejected, null)
    } }
}

internal val oauthTransport = SharedHttpClient.instance.newBuilder()
    .proxy(Proxy.NO_PROXY).dns(PublicImageDns()).build()

internal fun oauthUrl(raw: String): HttpUrl = raw.toHttpUrl().also {
    require(it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null)
    // OkHttp can connect to an IP literal without consulting its DNS implementation.
    if (':' in it.host || it.host.all { c -> c.isDigit() || c == '.' }) {
        require(publicImageAddress(InetAddress.getByName(it.host)))
    }
    require(it.host != "localhost" && !it.host.endsWith(".localhost"))
}

/** Blocking protocol operations run on the host's IO dispatcher. Only public clients are registered. */
class McpOAuth internal constructor(private val http: OkHttpClient, private val checkedUrl: (String) -> HttpUrl,
    private val clock: () -> Long) : McpOAuthProtocol {
    constructor() : this(oauthTransport.newBuilder().callTimeout(15, TimeUnit.SECONDS).build(), ::oauthUrl, System::currentTimeMillis)

    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val random = SecureRandom()
    private fun nonce() = encoder.encodeToString(ByteArray(32).also(random::nextBytes))
    private fun document(url: HttpUrl, body: RequestBody? = null): JsonObject {
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .apply { if (body != null) post(object : RequestBody() {
                override fun isOneShot() = true
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun writeTo(sink: okio.BufferedSink) = body.writeTo(sink)
            }) }.build()
        return http.newCall(request).execute().use { res ->
            if (!res.isSuccessful) {
                val invalidGrant = res.code == 400 && body is FormBody && runCatching {
                    val source = res.body.source()
                    !source.request(65_537) && Json.parseToJsonElement(source.readUtf8()).jsonObject["error"]
                        ?.jsonPrimitive?.content in setOf("invalid_grant", "invalid_client", "unauthorized_client")
                }.getOrDefault(false)
                throw DiscoveryFailure(res.code, invalidGrant)
            }
            val source = res.body.source()
            require(!source.request(65_537))
            Json.parseToJsonElement(source.readUtf8()).jsonObject
        }
    }
    private class DiscoveryFailure(val status: Int, val invalidGrant: Boolean) : IOException("OAuth endpoint rejected request")

    override fun discover(resource: String, hint: Map<String?, String>?): McpOAuthMetadata {
        val target = checkedUrl(validateMcpUrl(resource))
        val challenge = hint ?: http.newCall(Request.Builder().url(target).header("Accept", "application/json, text/event-stream")
            .build()).execute().use { res ->
            if (res.code == 401) res.challenges().firstOrNull { it.scheme.equals("Bearer", true) }?.authParams else null
        }
        val suffix = target.encodedPath.trimEnd('/')
        val wellKnown = target.newBuilder().encodedPath("/.well-known/oauth-protected-resource").build()
        val metadata = challenge?.get("resource_metadata")?.let { document(checkedUrl(it)) } ?: try {
            document(wellKnown.newBuilder().encodedPath(wellKnown.encodedPath + suffix).build())
        } catch (e: DiscoveryFailure) {
            if (e.status != 404 || suffix.isEmpty()) throw e
            document(wellKnown)
        }
        val identifier = metadata.text("resource")
        val canonical = checkedUrl(identifier)
        require(canonical.scheme == target.scheme && canonical.host == target.host && canonical.port == target.port &&
            canonical.query == null && (target.encodedPath == canonical.encodedPath ||
            target.encodedPath.startsWith(canonical.encodedPath.trimEnd('/') + "/")))
        val issuer = metadata.getValue("authorization_servers").jsonArray.first().jsonPrimitive.content
        val base = checkedUrl(issuer)
        require(base.query == null)
        val asMetadata = authorizationMetadata(base)
        require(asMetadata.text("issuer") == issuer)
        require(JsonPrimitive("S256") in asMetadata.getValue("code_challenge_methods_supported").jsonArray)
        val scope = challenge?.get("scope") ?: metadata["scopes_supported"]?.jsonArray?.joinToString(" ") { it.jsonPrimitive.content }
        // The authorization server can compare resource indicators as exact strings.
        return McpOAuthMetadata(identifier, issuer, asMetadata, scope)
    }

    private fun authorizationMetadata(base: HttpUrl): JsonObject {
        val path = base.encodedPath.trimEnd('/')
        val candidates = listOf(
            "/.well-known/oauth-authorization-server$path",
            "/.well-known/openid-configuration$path",
            "$path/.well-known/openid-configuration"
        ).distinct()
        for (candidate in candidates.dropLast(1)) {
            try {
                return document(base.newBuilder().encodedPath(candidate).build())
            } catch (missing: DiscoveryFailure) {
                if (missing.status != 404) throw missing
            }
        }
        return document(base.newBuilder().encodedPath(candidates.last()).build())
    }

    override fun begin(id: String, resource: String, suppliedId: String, discovered: McpOAuthMetadata?): McpAuthorization {
        val metadata = discovered ?: discover(resource)
        val asMetadata = metadata.server
        val issuer = metadata.issuer
        val base = checkedUrl(issuer)
        val endpoint = checkedUrl(asMetadata.text("token_endpoint"))
        val auth = checkedUrl(asMetadata.text("authorization_endpoint"))
        http.dns.lookup(auth.host)
        val requireIssuer = asMetadata["authorization_response_iss_parameter_supported"]?.jsonPrimitive?.booleanOrNull == true
        require(requireIssuer || (auth.host == base.host && auth.port == base.port))
        require(auth.queryParameterNames.intersect(setOf("response_type","client_id","redirect_uri","state",
            "code_challenge","code_challenge_method","resource","scope")).isEmpty())
        val client = suppliedId.trim().ifEmpty {
            val registration = buildJsonObject {
                put("client_name", "Theta"); put("token_endpoint_auth_method", "none")
                putJsonArray("redirect_uris") { add(MCP_OAUTH_REDIRECT) }
                putJsonArray("grant_types") { add("authorization_code"); add("refresh_token") }
                putJsonArray("response_types") { add("code") }
            }
            document(checkedUrl(asMetadata.text("registration_endpoint")),
                registration.toString().toRequestBody("application/json".toMediaType())).text("client_id")
        }
        val verifier = nonce()
        val state = id + "." + nonce()
        val scope = metadata.scope
        val browser = auth.newBuilder().addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", MCP_OAUTH_REDIRECT).addQueryParameter("client_id", client)
            .addQueryParameter("resource", metadata.canonical).addQueryParameter("state", state)
            .addQueryParameter("code_challenge_method", "S256").addQueryParameter("code_challenge",
                encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))))
            .apply { if (!scope.isNullOrBlank()) addQueryParameter("scope", scope) }.build()
        return McpAuthorization(browser.toString(), McpLogin(state, verifier, issuer, endpoint.toString(), client,
            metadata.canonical, clock() + 600_000, requireIssuer))
    }

    override fun exchange(login: McpLogin, state: String, code: String, issuer: String?): McpGrant {
        require(state == login.state && clock() < login.expires && code.isNotBlank())
        require((issuer == null && !login.requireIssuer) || issuer == login.issuer)
        return tokens(login.issuer, login.endpoint, login.clientId, login.resource, null, FormBody.Builder()
            .add("grant_type", "authorization_code").add("code", code).add("code_verifier", login.verifier)
            .add("redirect_uri", MCP_OAUTH_REDIRECT))
    }

    override fun refresh(grant: McpGrant): McpGrant = try {
        tokens(grant.issuer, grant.endpoint, grant.clientId, grant.resource, grant.refresh,
            FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", grant.refresh ?: throw McpLoginRequired()))
    } catch (failure: DiscoveryFailure) {
        if (failure.invalidGrant || failure.status == 401) throw McpLoginRequired()
        throw failure
    }

    private fun tokens(issuer: String, endpoint: String, client: String, resource: String, oldRefresh: String?,
        form: FormBody.Builder): McpGrant {
        val response = document(checkedUrl(endpoint), form.add("client_id", client).add("resource", resource).build())
        require(response.text("token_type").equals("Bearer", true))
        val access = response.text("access_token")
        require(access.length <= 8192 && access.all { it in '!'..'~' })
        val expires = response["expires_in"]?.let {
            val ttl = it.jsonPrimitive.long
            require(ttl >= 0)
            clock() + ttl.coerceAtMost(Int.MAX_VALUE.toLong()) * 1000
        } ?: Long.MAX_VALUE
        return McpGrant(issuer, endpoint, client, resource, access,
            response["refresh_token"]?.let { response.text("refresh_token") } ?: oldRefresh, expires)
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.let {
        require(it.isString && it.content.isNotBlank())
        it.content
    }
}
