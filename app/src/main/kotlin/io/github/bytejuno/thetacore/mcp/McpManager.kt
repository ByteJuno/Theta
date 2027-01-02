package io.github.bytejuno.thetacore.mcp

import io.github.bytejuno.thetacore.agent.mcp.*
import io.github.bytejuno.thetacore.plugin.FrozenToolCatalog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal data class McpConnectionView(val id: String, val name: String, val url: String,
    val enabled: Boolean, val hasToken: Boolean, val header: String, val state: String = "disabled", val tools: Int = 0,
    val oauthClient: String? = null, val authorized: Boolean = false) {
    val ready: Boolean get() = state == "ready" || state == "on_demand"
}

private val hintSpaces = Regex("\\s+")

internal fun mcpReferenceHint(description: String) = description.take(160)
    .trimEnd { it.isHighSurrogate() }.replace(hintSpaces, " ").trim()

// Metadata for the local picker only. Never pass a connection, endpoint or credentials to chat.
internal data class McpReferenceServer(val id: String, val name: String, val revision: String,
    val tools: List<McpReferenceTool>)
internal data class McpReferenceTool(val name: String, val generation: Long, val hint: String)

/** One process owner. IO never holds DefinitionGate; epochs prevent stale refresh publication. */
internal class McpManager(private val store: McpConnectionStore, private val scope: CoroutineScope,
    private val oauth: McpOAuthProtocol = McpOAuth(),
    private val dataAdmissionAllowed: () -> Boolean = { true }) {
    private val blocked = MutableStateFlow(!dataAdmissionAllowed())
    val recoveryBlocked: StateFlow<Boolean> = blocked.asStateFlow()
    private val mutex = Mutex()
    private val exchanging = mutableMapOf<String, String>()
    private val states = MutableStateFlow<List<McpConnectionView>>(emptyList())
    val calls = McpCalls()
    val connections: StateFlow<List<McpConnectionView>> = states.asStateFlow()
    private val errors = MutableStateFlow(false)
    val loadFailed: StateFlow<Boolean> = errors.asStateFlow()
    private val recovery = MutableStateFlow(false)
    val replacementAllowed: StateFlow<Boolean> = recovery.asStateFlow()
    private var catalog: FrozenToolCatalog? = null
    private val bindings = mutableMapOf<String, Binding>()
    // A toggle changes the request binding, but the server still owns the same rotating grant.
    private class GrantRefresh(var revision: String, val lock: Mutex = Mutex())
    private val grantRefreshes = mutableMapOf<String, GrantRefresh>()
    internal fun exportSecrets(): List<String> = store.read().flatMap {
        listOfNotNull(it.token, it.grant?.access, it.grant?.refresh, it.login?.verifier)
    }
    private class Binding(val connection: McpConnection, val source: McpCallSource) {
        val version = connection.revision
        val requests = McpRequestScope()
        lateinit var tokens: McpTokenSource
        var discovered: McpOAuthMetadata? = null
        lateinit var client: McpClient
        val clientGeneration = AtomicLong()
        var initialized = false
        var refresh: Job? = null
        var listener: Job? = null
        var timer: Job? = null
        val invalidations = AtomicLong()
    }

    /** Read only the already published directory. No discovery, calls, grants or run registration. */
    suspend fun referenceServers(): List<McpReferenceServer> = mutex.withLock {
        val target = catalog ?: return@withLock emptyList()
        if (!dataAdmissionAllowed() || errors.value || blocked.value) return@withLock emptyList()
        states.value.mapNotNull { view ->
            if (!view.enabled || view.state != "ready") return@mapNotNull null
            val binding = bindings[view.id] ?: return@mapNotNull null
            val entries = target.gate.freshDefinitions("mcp/${view.id}") ?: return@mapNotNull null
            McpReferenceServer(view.id, view.name, binding.version, entries.map { tool ->
                McpReferenceTool(tool.toolKey.substringAfterLast('/'), tool.generation,
                    mcpReferenceHint(tool.description))
            })
        }
    }

    suspend fun attach(target: FrozenToolCatalog) {
        mutex.withLock { check(catalog == null); catalog = target }
        reload()
    }
    suspend fun reload() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!admissionAllowedLocked()) return@withLock
            try {
                val records = credentials { store.read() }
                errors.value = false
                recovery.value = false
                states.value = records.map { record ->
                    states.value.firstOrNull { it.id == record.id && record.id in bindings }
                        ?: view(record, if (record.enabled) "refreshing" else "disabled")
                }
                records.filter { it.enabled && it.id !in bindings }.forEach(::startLocked)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                credentialFailure(e)
            }
        }
    }
    suspend fun save(id: String?, name: String, url: String, enabled: Boolean, token: String?, header: String): String =
        withContext(Dispatchers.IO) { mutex.withLock {
            if (!admissionAllowedLocked() && enabled) throw McpSettingsException()
            val old = credentials { store.read() }.firstOrNull { it.id == id }
            if (token == null && old?.hasCredentials() == true && (old.url != url || old.header != header))
                throw McpSettingsException()
            val value = McpConnection(id ?: UUID.randomUUID().toString(), name.trim(), validateMcpUrl(url.trim()),
                enabled, token ?: old?.token.orEmpty(), header)
            credentials { store.save(value) }
            grantRefreshes.remove(value.id)
            stopLocked(value.id)
            if (old != null && old.url != value.url) calls.disconnect(value.id, forget = true)
            states.value = (states.value.filterNot { it.id == value.id } + view(value, if (enabled) "refreshing" else "disabled"))
            if (enabled) startLocked(value)
            value.id
        } }
    suspend fun replaceUnreadable(name: String, url: String, token: String, header: String): String =
        withContext(Dispatchers.IO) { mutex.withLock {
            val value = McpConnection(UUID.randomUUID().toString(), name.trim(), validateMcpUrl(url.trim()),
                false, token, header)
            credentials { store.replaceUnreadable(value) }
            grantRefreshes.clear()
            bindings.keys.toList().forEach(::stopLocked)
            calls.clear()
            states.value = listOf(view(value, "disabled"))
            errors.value = false; recovery.value = false
            value.id
        } }
    suspend fun enable(id: String, enabled: Boolean) = withContext(Dispatchers.IO) { mutex.withLock {
        if (!admissionAllowedLocked() && enabled) throw McpSettingsException()
        // Disabling is local and immediate even when credentials cannot be read or persisted.
        stopLocked(id)
        update(id, "disabled", 0)
        val previous = credentials { store.read() }.first { it.id == id }
        val record = previous.enabled(enabled)
        credentials { store.save(record) }
        grantRefreshes[id]?.takeIf { it.revision == previous.revision }?.revision = record.revision
        states.value = states.value.map { if (it.id == id) view(record, if (enabled) "refreshing" else "disabled") else it }
        if (enabled) startLocked(record)
    } }
    suspend fun delete(id: String) = withContext(Dispatchers.IO) { mutex.withLock {
        stopLocked(id); update(id, "disabled", 0)
        credentials { store.delete(id) }
        calls.disconnect(id, forget = true)
        grantRefreshes.remove(id)
        states.value = states.value.filterNot { it.id == id }
    } }
    suspend fun refresh(id: String) = mutex.withLock {
        if (!admissionAllowedLocked()) return@withLock
        bindings[id]?.let { b ->
            // Explicit refresh starts a new session. Old calls keep their own client; no replay.
            b.listener?.cancel(); b.listener = null
            b.client = client(b); b.initialized = false
            requestRefreshLocked(b)
        }
    }

    suspend fun beginLogin(id: String?, name: String, url: String, clientId: String): String = withContext(Dispatchers.IO) {
        val old = mutex.withLock {
            check(admissionAllowedLocked())
            id?.let { credentials { store.read() }.first { record -> record.id == id } }
        }
        val connectionId = old?.id ?: UUID.randomUUID().toString()
        val target = validateMcpUrl(url.trim())
        val discovered = mutex.withLock { bindings[connectionId]?.takeIf { it.connection.url == target }?.discovered }
        val authorization = oauth.begin(connectionId, target, clientId, discovered)
        mutex.withLock {
            check(admissionAllowedLocked())
            val current = credentials { store.read() }.firstOrNull { it.id == connectionId }
            check(current?.revision == old?.revision && current?.enabled == old?.enabled)
            val candidate = McpConnection(connectionId, name.trim(), target, current?.enabled ?: true,
                oauthClient = clientId.trim())
            val record = (current ?: candidate).authorization(current?.grant, authorization.pending,
                McpLoginTarget(candidate.name, candidate.url, clientId.trim()))
            if (current == null) installOAuthLocked(record) else credentials { store.save(record) }
            exchanging.remove(connectionId)
        }
        authorization.browserUrl
    }

    suspend fun finishLogin(state: String, code: String?, issuer: String?) = withContext(Dispatchers.IO) {
        val id = state.substringBeforeLast('.')
        val record = mutex.withLock {
            check(admissionAllowedLocked())
            val current = credentials { store.read() }.first { it.id == id }
            check(current.login?.state == state)
            credentials { store.save(current.authorization(current.grant, null)) }
            if (code != null) exchanging[id] = state
            current
        }
        requireNotNull(code)
        try {
            val grant = oauth.exchange(checkNotNull(record.login), state, code, issuer)
            mutex.withLock {
                check(admissionAllowedLocked() && exchanging[id] == state)
                val current = credentials { store.read() }.first { it.id == id }
                check(current.revision == record.revision && current.enabled == record.enabled)
                val target = record.loginTarget ?: McpLoginTarget(record.name, record.url, checkNotNull(record.oauthClient))
                installOAuthLocked(McpConnection(id, target.name, target.url, current.enabled,
                    oauthClient = target.clientId, grant = grant))
            }
        } finally {
            withContext(NonCancellable) { mutex.withLock { if (exchanging[id] == state) exchanging.remove(id) } }
        }
    }

    suspend fun logout(id: String) = withContext(Dispatchers.IO) { mutex.withLock {
        val current = credentials { store.read() }.first { it.id == id && it.oauthClient != null }
        installOAuthLocked(McpConnection(id, current.name, current.url, false, oauthClient = current.oauthClient))
    } }

    private fun installOAuthLocked(record: McpConnection) {
        credentials { store.save(record) }
        grantRefreshes.remove(record.id)
        stopLocked(record.id)
        if (states.value.any { it.id == record.id && it.url != record.url }) calls.disconnect(record.id, forget = true)
        states.value = states.value.filterNot { it.id == record.id } + view(record, if (record.enabled) "refreshing" else "disabled")
        if (record.enabled) startLocked(record)
    }

    private fun currentLocked(b: Binding): McpConnection {
        check(admissionAllowedLocked() && bindings[b.connection.id] === b)
        return credentials { store.read() }.first { it.id == b.connection.id && it.revision == b.version }
    }

    private fun admissionAllowedLocked(): Boolean {
        blocked.value = !dataAdmissionAllowed()
        if (blocked.value) {
            bindings.keys.toList().forEach(::stopLocked)
            states.value = states.value.map { it.copy(state = "recovery_blocked", tools = 0) }
        }
        return !blocked.value
    }
    private fun startLocked(connection: McpConnection) {
        if (connection.oauthClient != null && connection.grant == null) return
        if (!admissionAllowedLocked() || catalog == null) return
        val b = Binding(connection, calls.connect(connection.id))
        if (connection.oauthClient != null) b.tokens = tokens(b)
        b.client = client(b)
        bindings[connection.id] = b
        requestRefreshLocked(b)
    }
    private fun tokens(b: Binding): McpTokenSource {
        val id = b.connection.id
        val refresh = grantRefreshes[id]?.takeIf { it.revision == b.version }
            ?: GrantRefresh(b.version).also { grantRefreshes[id] = it }
        return McpRefreshingTokens(oauth, lock = refresh.lock,
            read = { mutex.withLock { currentLocked(b).grant } },
            replace = { expected, grant -> mutex.withLock {
                check(admissionAllowedLocked() && grantRefreshes[id] === refresh)
                val current = credentials { store.read() }.first { it.id == id }
                check(current.revision == refresh.revision && current.grant?.access == expected)
                val next = current.authorization(grant, current.login, current.loginTarget)
                if (grant == null) installOAuthLocked(next) else credentials { store.save(next) }
            } })
    }
    private fun client(b: Binding): McpClient {
        val connection = b.connection
        val generation = catalog?.gate?.withGate { b.clientGeneration.incrementAndGet() }
            ?: b.clientGeneration.incrementAndGet()
        val endpoint = McpEndpoint(connection.url, connection.token, connection.header,
            if (connection.oauthClient != null) b.tokens else null)
        return McpClient(endpoint, requests = b.requests, sessionInvalid = {
            catalog?.gate?.withGate {
                if (b.clientGeneration.get() != generation) return@withGate
                b.invalidations.incrementAndGet()
                catalog?.beginMcpRefresh(connection.id)
                catalog?.gate?.clearFreshness("mcp/${connection.id}")
            }
            scope.launch { mutex.withLock {
                if (bindings[connection.id] === b && b.clientGeneration.get() == generation) {
                    b.timer?.cancel(); b.listener?.cancel()
                    update(connection.id, "failed", 0)
                }
            } }
        }) {
            // Mark pending synchronously on notification, before scheduling network work.
            catalog?.gate?.withGate {
                if (b.clientGeneration.get() != generation) return@withGate
                b.invalidations.incrementAndGet()
                catalog?.beginMcpRefresh(connection.id)
            }
            scope.launch { mutex.withLock {
                if (bindings[connection.id] === b && b.clientGeneration.get() == generation) requestRefreshLocked(b)
            } }
        }
    }
    private fun stopLocked(id: String) {
        calls.disconnect(id)
        val stop = {
            catalog?.revokeMcp(id)
            bindings.remove(id)?.let {
                it.invalidations.incrementAndGet()
                it.clientGeneration.incrementAndGet()
                it.requests.close()
                it.refresh?.cancel(); it.listener?.cancel(); it.timer?.cancel()
            }
            Unit
        }
        catalog?.gate?.withGate(stop) ?: stop()
    }
    private fun credentialFailure(error: Exception) {
        errors.value = true
        recovery.value = (error as? McpSettingsException)?.replacementAllowed == true
        bindings.keys.toList().forEach(::stopLocked)
        states.value = states.value.map { it.copy(state = "failed", tools = 0) }
    }
    private inline fun <T> credentials(action: () -> T): T = try { action() }
        catch (e: McpSettingsException) { credentialFailure(e); throw e }
    private fun requestRefreshLocked(b: Binding) {
        if (!admissionAllowedLocked()) return
        val target = catalog ?: return
        val epoch = target.gate.withGate {
            target.beginMcpRefresh(b.connection.id)
            target.gate.clearFreshness("mcp/${b.connection.id}")
            b.invalidations.incrementAndGet()
        }
        b.timer?.cancel()
        // A notification during a refresh must supersede its response, not be lost.
        b.refresh?.cancel()
        update(b.connection.id, "refreshing", 0)
        val refreshClient = b.client
        b.refresh = scope.launch {
            try {
                val directory = withTimeout(30_000) {
                    if (!b.initialized) {
                        refreshClient.initialize()
                        mutex.withLock {
                            currentCoroutineContext().ensureActive()
                            if (b.client === refreshClient) b.initialized = true
                        }
                    }
                    refreshClient.listTools()
                }
                mutex.withLock {
                    currentCoroutineContext().ensureActive()
                    if (!admissionAllowedLocked() || bindings[b.connection.id] !== b || b.client !== refreshClient) return@withLock
                    if (!publishLocked(target, b, refreshClient, directory, epoch)) return@withLock
                    if (b.listener?.isActive != true) b.listener = scope.launch {
                        try { refreshClient.listen() } catch (c: CancellationException) { throw c }
                        catch (_: Exception) { /* TTL still guards admission; no reconnect/replay loop. */ }
                    }
                }
            } catch (c: CancellationException) {
                if (c !is TimeoutCancellationException || !currentCoroutineContext().isActive) throw c
                mutex.withLock { if (bindings[b.connection.id] === b && b.client === refreshClient) update(b.connection.id, "failed", 0) }
            }
            catch (failure: Exception) {
                val hint = (failure as? McpException)?.bearerChallenge
                val discovered = if (hint != null && b.connection.oauthClient == null && b.connection.url.startsWith("https://")) {
                    withContext(Dispatchers.IO) {
                        try { oauth.discover(b.connection.url, hint) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                } else null
                mutex.withLock {
                    if (bindings[b.connection.id] === b && b.client === refreshClient) {
                        b.discovered = discovered
                        update(b.connection.id, if (discovered != null) "oauth_available" else "failed", 0)
                    }
                    // Existing registrations remain REFRESH_PENDING. Explicit retry can restore them.
                }
            }
        }
    }
    private fun publishLocked(target: FrozenToolCatalog, b: Binding, client: McpClient,
        directory: McpDirectory, epoch: Long): Boolean = target.gate.withGate {
        if (b.invalidations.get() != epoch) return@withGate false
        val id = b.connection.id
        val onDemand = directory.ttlMs == 0L
        target.replaceMcp(id, b.version, directory.tools.map { definition ->
            val registration = object : McpCallAdmission {
                override suspend fun validate() {
                    if (onDemand) revalidate(target, b, client, directory, epoch)
                }

                override fun submit(enqueue: () -> Unit) = target.gate.withGate {
                    // OAuth lookup may have suspended since validation. Never submit a superseded call.
                    if (!scope.isActive || !dataAdmissionAllowed() || b.invalidations.get() != epoch ||
                        (!onDemand && target.gate.freshDefinitions("mcp/$id") == null) ||
                        target.toolForKey("mcp/$id/${definition.name}") !== tool) throw McpUnknownToolException()
                    enqueue()
                }
                lateinit var tool: McpTool
            }
            McpTool(client, definition, b.source, registration).also { registration.tool = it }
        })
        if (onDemand) {
            // Discovery snapshot only: no freshness grant, timer, or picker exposure.
            update(id, "on_demand", directory.tools.size)
        } else {
            suspend fun expire() = mutex.withLock {
                if (bindings[id] === b && b.invalidations.get() == epoch) requestRefreshLocked(b)
            }
            target.gate.setFreshness("mcp/$id", target.mcpKeys(id), directory.ttlMs) { scope.launch { expire() } }
            update(id, "ready", directory.tools.size)
            b.timer = scope.launch { delay(directory.ttlMs); expire() }
        }
        true
    }

    /** One complete list per submission, including explicit input continuations. Never share a
     * success between callers. A changed snapshot is for future runs, not the approved call. */
    private suspend fun revalidate(target: FrozenToolCatalog, b: Binding, client: McpClient,
        snapshot: McpDirectory, epoch: Long) {
        val id = b.connection.id
        fun current() = admissionAllowedLocked() && bindings[id] === b && b.client === client &&
            b.invalidations.get() == epoch
        mutex.withLock { if (!current()) throw McpUnknownToolException() }
        val result = try {
            withTimeoutOrNull(30_000) { client.listTools() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            if (!current()) throw McpUnknownToolException()
            if (result == snapshot) return
            target.gate.withGate {
                if (!b.invalidations.compareAndSet(epoch, epoch + 1)) throw McpUnknownToolException()
                target.beginMcpRefresh(id)
                try {
                    if (result == null) throw McpException()
                    publishLocked(target, b, client, result, epoch + 1)
                } catch (_: Exception) {
                    update(id, "failed", 0)
                }
            }
        }
        throw McpUnknownToolException()
    }

    private fun update(id: String, state: String, count: Int) {
        states.value = states.value.map { if (it.id == id) it.copy(state = state, tools = count) else it }
    }
    private fun view(c: McpConnection, state: String) = McpConnectionView(c.id, c.name, c.url, c.enabled,
        c.token.isNotEmpty(), c.header, if (c.oauthClient != null && c.grant == null) "login_required" else state,
        oauthClient = c.oauthClient, authorized = c.grant != null)
    private fun McpConnection.hasCredentials() = token.isNotEmpty()
}
