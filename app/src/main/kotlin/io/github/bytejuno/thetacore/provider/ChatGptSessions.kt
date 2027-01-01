package io.github.bytejuno.thetacore.provider

import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import io.github.bytejuno.thetacore.agent.provider.openai.validApiKey
import io.github.bytejuno.thetacore.storage.SecretCipher
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

internal class PlanCatalogFailure : IOException()
internal class PlanHttpFailure(val status: Int) : IOException()
internal fun interface PlanHttp {
    fun request(url: String, fields: Map<String, String>?, bearer: String?): JSONObject
}

internal class PlanNetwork : PlanHttp {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(25, TimeUnit.SECONDS).build()

    override fun request(url: String, fields: Map<String, String>?, bearer: String?): JSONObject {
        val request = Request.Builder().url(url).apply {
            if (bearer != null) {
                require(url == "$PLAN_API/models" && validApiKey(bearer))
                header("Authorization", "Bearer $bearer")
            }
            if (fields != null) {
                require(url in setOf(TOKEN_URL, REVOKE_URL))
                val form = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
                post(object : okhttp3.RequestBody() {
                    override fun isOneShot() = true
                    override fun contentType() = form.contentType()
                    override fun contentLength() = form.contentLength()
                    override fun writeTo(sink: okio.BufferedSink) = form.writeTo(sink)
                })
            }
        }.build()
        return client.newCall(request).execute().use { response ->
            if (response.code != 200) throw PlanHttpFailure(response.code)
            if (url == REVOKE_URL) return@use JSONObject()
            val body = response.body.source()
            require(!body.request(2_097_153L))
            JSONObject(body.readUtf8())
        }
    }
}

private const val TOKEN_URL = "$PLAN_ISSUER/api/accounts/oauth/token"
private const val REVOKE_URL = "$PLAN_ISSUER/api/accounts/oauth/revoke"
internal class PlanStore(private val file: File, private val cipher: SecretCipher) {
    fun read(): JSONObject = if (file.exists()) JSONObject(String(cipher.decrypt(file.readBytes()), Charsets.UTF_8))
        else JSONObject().put("host", "urn:uuid:" + UUID.randomUUID()).put("accounts", JSONArray())

    fun save(value: JSONObject) {
        val bytes = cipher.encrypt(value.toString().toByteArray())
        val temp = File.createTempFile("plan-", ".tmp", requireNotNull(file.parentFile))
        try {
            FileOutputStream(temp).use {
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }
}

internal fun planModels(source: JSONArray): List<EnabledModel> = buildList {
    val seen = mutableSetOf<String>()
    for (i in 0 until source.length()) {
        val item = source.optJSONObject(i) ?: continue
        val id = item.opt("slug") as? String ?: continue
        if (item.optString("visibility") != "list" || !id.matches(Regex("[a-zA-Z0-9._:-]{1,256}")) || !seen.add(id)) continue
        val name = (item.opt("display_name") as? String).orEmpty().trim().take(MAX_PROFILE_NAME_CHARS)
        add(EnabledModel(id, alias = name.takeIf { validProfileDisplayName(it) && it != id }))
        if (size >= PROVIDER_MODEL_LIMIT) break
    }
}

internal data class PlanAccount(val id: String, val label: String, val signedIn: Boolean, val count: Int)
internal class ChatGptSessions(
    private val store: PlanStore, private val http: PlanHttp,
    private val publish: (List<PlanProvider>) -> Unit,
    private val now: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    private val mutex = Mutex()
    private val authorizing = Mutex()
    private val streams = mutableMapOf<String, PlanStreams>()
    private val mutable = MutableStateFlow(emptyList<PlanAccount>())
    val accounts = mutable.asStateFlow()
    private suspend fun <T> locked(block: suspend (JSONObject) -> T) =
        withContext(Dispatchers.IO) { mutex.withLock { block(store.read()) } }

    private fun rows(root: JSONObject): List<JSONObject> {
        val array = root.getJSONArray("accounts")
        return List(array.length()) { array.getJSONObject(it) }
    }

    private fun notifyAccounts(root: JSONObject) {
        val providers = mutableListOf<PlanProvider>()
        val live = rows(root).filter { it.has("access") }.map { it.getString("session") }.toSet()
        (streams.keys - live).forEach { streams.remove(it)?.close() }
        val labels = rows(root).mapIndexed { index, row ->
            val id = row.getString("id")
            val label = "ChatGPT · " + (index + 1)
            val models = row.optJSONArray("models")?.let(::planModels).orEmpty()
            val signed = row.has("access")
            val session = row.optString("session")
            if (signed && models.isNotEmpty()) {
                providers.add(PlanProvider(id, label, models, streams.getOrPut(session) { PlanStreams() }) { access(id, session) })
            }
            PlanAccount(id, label, signed, models.size)
        }
        publish(providers)
        mutable.value = labels
    }

    suspend fun load() = locked { notifyAccounts(it) }

    suspend fun signIn(id: String?, showPage: (PlanLoginPage?) -> Unit) {
        check(authorizing.tryLock())
        try {
            val (host, client, previous) = locked { root ->
                val selected = id?.let { rows(root).single { it.getString("id") == id } }
                store.save(root)
                Triple(root.getString("host"), selected?.getString("client"), selected?.optString("session"))
            }
            val (attempt, grant) = try {
                authorizePlan(host, client, showPage)
            } finally {
                // The browser cannot help once the callback has arrived, even if model sync is slow.
                showPage(null)
            }
            currentCoroutineContext().ensureActive()
            complete(id, host, attempt, grant, previous)
        } finally {
            authorizing.unlock()
        }
    }

    internal suspend fun complete(id: String?, host: String, attempt: PlanAttempt, grant: PlanGrant,
        previous: String? = null) = locked { root ->
        require(root.getString("host") == host)
        val account = id?.let { rows(root).single { it.getString("id") == id && it.getString("client") == grant.client } }
        if (previous != null) require(account?.optString("session") == previous)
        if (account == null) require(rows(root).none { it.getString("client") == grant.client })
        val tokens = http.request(TOKEN_URL, mapOf(
            "grant_type" to "authorization_code", "client_id" to grant.client, "resource" to PLAN_API,
            "code" to grant.code, "code_verifier" to attempt.verifier, "redirect_uri" to attempt.redirect,
        ), null)
        val identity = verify(tokens, grant.client, attempt.nonce)
        currentCoroutineContext().ensureActive()
        if (account != null) require(account.getString("sub") == identity)
        val row = account ?: JSONObject().put("id", UUID.randomUUID().toString())
            .put("client", grant.client).put("sub", identity).also { root.getJSONArray("accounts").put(it) }
        row.put("session", UUID.randomUUID().toString())
        replaceTokens(row, tokens, false)
        currentCoroutineContext().ensureActive()
        store.save(root)
        notifyAccounts(root)
        fetchModels(root, row)
    }

    private fun verify(tokens: JSONObject, client: String, nonce: String?): String =
        verifyPlanIdentity(tokens.getString("id_token"),
            http.request("$PLAN_ISSUER/.well-known/jwks.json", null, null), client, nonce, now())

    private fun replaceTokens(row: JSONObject, tokens: JSONObject, refreshing: Boolean) {
        val scopes = if (refreshing && !tokens.has("scope")) row.getString("scope") else tokens.getString("scope")
        if (!scopes.split(' ').containsAll(listOf(PLAN_SCOPE, "resource.invoke"))) throw PlanDenied()
        require(tokens.getString("token_type").equals("Bearer", true))
        val access = tokens.get("access_token") as String
        val refresh = if (refreshing && !tokens.has("refresh_token")) row.getString("refresh") else tokens.get("refresh_token") as String
        require(validApiKey(access) && validApiKey(refresh))
        val expires = tokens.getLong("expires_in")
        require(expires in 1..31_536_000)
        row.put("access", access).put("refresh", refresh).put("scope", scopes).put("expiry", now() + expires)
        if (tokens.has("id_token")) row.put("identity", tokens.getString("id_token"))
    }

    private fun forgetSession(root: JSONObject, row: JSONObject) {
        listOf("access", "refresh", "identity", "session", "scope", "expiry", "models").forEach { row.remove(it) }
        store.save(root)
        notifyAccounts(root)
    }

    private fun token(root: JSONObject, row: JSONObject): String {
        if (row.getLong("expiry") <= now() + 60) {
            val client = row.getString("client")
            try {
                val tokens = http.request(TOKEN_URL, mapOf("grant_type" to "refresh_token", "client_id" to client,
                    "refresh_token" to row.getString("refresh"), "resource" to PLAN_API), null)
                if (tokens.has("id_token")) require(verify(tokens, client, null) == row.getString("sub"))
                replaceTokens(row, tokens, true)
                store.save(root)
            } catch (failure: PlanHttpFailure) {
                if (failure.status in setOf(400, 401, 403)) forgetSession(root, row)
                throw failure
            } catch (failure: PlanDenied) {
                forgetSession(root, row)
                throw failure
            }
        }
        return row.getString("access")
    }

    private suspend fun access(id: String, session: String) = locked { root ->
        token(root, rows(root).single { it.getString("id") == id && it.optString("session") == session && it.has("access") })
    }

    suspend fun refreshModels(id: String) = locked { root ->
        fetchModels(root, rows(root).single { it.getString("id") == id })
    }

    private fun fetchModels(root: JSONObject, row: JSONObject) {
        val bearer = token(root, row)
        val list = try {
            http.request("$PLAN_API/models", null, bearer).getJSONArray("models")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw PlanCatalogFailure()
        }
        val compact = JSONArray()
        planModels(list).forEach {
            compact.put(JSONObject().put("visibility", "list").put("slug", it.modelId).put("display_name", it.label))
        }
        row.put("models", compact)
        store.save(root)
        notifyAccounts(root)
    }

    suspend fun signOut(id: String): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        val data = locked { root ->
            val row = rows(root).single { it.getString("id") == id }
            val revoke = mapOf("token" to row.getString("refresh"), "token_type_hint" to "refresh_token",
                "client_id" to row.getString("client"))
            forgetSession(root, row)
            revoke
        }
        repeat(2) { trial ->
            try {
                http.request(REVOKE_URL, data, null)
                return@withContext true
            } catch (failure: Exception) {
                if (failure is PlanHttpFailure && failure.status < 500) return@withContext false
                if (trial == 0) delay(600)
            }
        }
        false
    }
}
