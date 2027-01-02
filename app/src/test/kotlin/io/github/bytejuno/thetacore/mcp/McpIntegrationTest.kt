package io.github.bytejuno.thetacore.mcp

import com.sun.net.httpserver.HttpServer
import io.github.bytejuno.thetacore.agent.execution.Schema202012Validator
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.mcp.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.remote.invokeRemoteTool
import io.github.bytejuno.thetacore.storage.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.UUID
import javax.crypto.KeyGenerator

class McpIntegrationTest {
    private val schema = Json.parseToJsonElement("""{"type":"object"}""").jsonObject
    private class MemoryStore : InvocationStore {
        override fun bindCoordinator(): ((String) -> Unit)? = null
        val data = linkedMapOf<String, InvocationRecord>()
        val blobs = mutableMapOf<String, ByteArray>()
        override fun records() = data.values.toList()
        override fun save(record: InvocationRecord, expectedRevision: Long?) {
            record.validate(); check(data[record.callId]?.revision == expectedRevision); data[record.callId] = record
        }
        override fun saveWithBlobs(record: InvocationRecord, expectedRevision: Long?, blobs: List<BlobWrite>) {
            blobs.forEach { this.blobs[it.ref.id] = it.bytes() }; save(record, expectedRevision)
        }
        override fun readBlob(ref: BlobRef, offset: Long, limit: Int) = blobs.getValue(ref.id).let {
            it.copyOfRange(offset.toInt(), minOf(it.size, offset.toInt() + limit))
        }
        override fun close() {}
    }
    private inner class Fixture(policy: ApprovalPolicy = ApprovalPolicy()) : AutoCloseable {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val budget = PluginExecutionBudget(4, 4)
        val gate = DefinitionGate()
        val store = MemoryStore()
        val validator = Schema202012Validator()
        val ledger = InvocationLedger(store, gate, validator, policy)
        val catalog = FrozenToolCatalog(gate, budget, owner, validator)
        val service = HostToolExecutionService(budget, owner, catalog, ledger, validator)
        init { ledger.recoverColdStart(UUID.randomUUID().toString()) }
        suspend fun register(client: McpClient, description: String = "Original", run: String = "run"): FrozenDefinition {
            catalog.replaceMcp("connection", "v1", listOf(McpTool(client, McpToolDefinition("remote", description, schema, null))))
            catalog.registerHost("host/blob_read", "1", io.github.bytejuno.thetacore.plugin.tools.HostBlobReadTool(ledger))
            return catalog.freeze(run).values.first { it.source == Source.MCP }
        }
        suspend fun prepare(definition: FrozenDefinition, index: Int = 0, args: String = "{}", unattended: Boolean = false): InvocationRecord {
            val input = InvocationInput(BindingValue("test", "request", null, index, null, UUID.randomUUID().toString()),
                "chain", "session", "run", "step", index, args, definition, unattended, Risk.WRITE)
            return (service.prepare(input) as Mutation.Applied).record
        }
        suspend fun approve(r: InvocationRecord): InvocationRecord =
            r.pending?.let { (service.decide(r.callId, it.id, Decision.ALLOW_ONCE) as Mutation.Applied).record } ?: r
        override fun close() { owner.cancel(); budget.close() }
    }
    private class Server(val result: (JsonObject) -> JsonObject?) : AutoCloseable {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}/mcp"
        @Volatile var calls = 0
        init {
            server.createContext("/mcp") { exchange ->
                if (exchange.requestMethod == "GET") { exchange.sendResponseHeaders(405, -1); exchange.close() }
                else {
                    val request = Json.parseToJsonElement(exchange.requestBody.readBytes().toString(Charsets.UTF_8)).jsonObject
                    calls++
                    val response = result(request)
                    if (response == null) {
                        exchange.responseHeaders.add("Content-Type", "text/event-stream")
                        val truncated = "data: {".toByteArray()
                        exchange.sendResponseHeaders(200, truncated.size.toLong()); exchange.responseBody.write(truncated)
                    } else {
                        val bytes = buildJsonObject {
                            put("jsonrpc", "2.0"); put("id", request["id"] ?: JsonNull)
                            response.forEach { (k,v) -> put(k,v) }
                        }.toString().toByteArray()
                        exchange.responseHeaders.add("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.write(bytes)
                    }
                    exchange.close()
                }
            }
            server.start()
        }
        override fun close() { server.stop(0) }
    }
    private suspend fun await(check: () -> Boolean) = withTimeout(5000) { while (!check()) delay(5) }

    private enum class DuringRotation { STAY_DISABLED, REENABLE, LOGOUT, DELETE, RELOGIN }

    private fun rotateDuring(action: DuringRotation) = runBlocking {
        val dir = Files.createTempDirectory("theta-mcp-rotation").toFile()
        val release = java.util.concurrent.CountDownLatch(1)
        val received = java.util.concurrent.CopyOnWriteArrayList<String>()
        val url = "https://mcp.invalid/"
        // Immediately expired access tokens force the next client to demonstrate which
        // refresh credential it loaded, without contacting a real MCP endpoint.
        fun grant(token: String) = McpGrant(url, url, "client", url, "access", token, 0L)
        val flow = object : McpOAuthProtocol by McpOAuth() {
            override fun refresh(grant: McpGrant): McpGrant {
                received += checkNotNull(grant.refresh)
                if (received.size != 1) throw java.io.IOException("End of test exchange")
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                return grant("rotated")
            }
            override fun begin(id: String, resource: String, suppliedId: String, discovered: McpOAuthMetadata?) =
                McpAuthorization("test", McpLogin("$id.state", "verifier", url, url, suppliedId, url, Long.MAX_VALUE, false))
            override fun exchange(login: McpLogin, state: String, code: String, issuer: String?) = grant("replacement")
        }
        try { Fixture().use { f ->
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
            store.save(McpConnection("one", "Example", url, true, oauthClient = "client", grant = grant("initial")))
            val manager = McpManager(store, f.owner, flow)
            manager.attach(f.catalog)
            await { received.isNotEmpty() }
            val originalJobs = f.owner.coroutineContext.job.children.toList()
            assertTrue(originalJobs.isNotEmpty())
            manager.enable("one", false)
            assertEquals("disabled", manager.connections.value.single().state)
            assertTrue(originalJobs.all { it.isCancelled })
            when (action) {
                DuringRotation.REENABLE -> manager.enable("one", true)
                DuringRotation.LOGOUT -> manager.logout("one")
                DuringRotation.DELETE -> manager.delete("one")
                DuringRotation.RELOGIN -> {
                    manager.beginLogin("one", "Replacement", url, "client")
                    manager.finishLogin("one.state", "code", null)
                }
                DuringRotation.STAY_DISABLED -> Unit
            }
            release.countDown()
            withTimeout(5000) { originalJobs.joinAll() }
            when (action) {
                DuringRotation.STAY_DISABLED, DuringRotation.REENABLE -> {
                    val record = store.read().single()
                    assertEquals("rotated", record.grant!!.refresh)
                    if (action == DuringRotation.STAY_DISABLED) {
                        assertFalse(record.enabled)
                        assertEquals(listOf("initial"), received.toList())
                        manager.enable("one", true)
                    }
                    await { received.size >= 2 }
                    assertEquals(listOf("initial", "rotated"), received.toList())
                    assertTrue(manager.connections.value.single().authorized)
                }
                DuringRotation.LOGOUT -> assertNull(store.read().single().grant)
                DuringRotation.DELETE -> assertTrue(store.read().isEmpty())
                DuringRotation.RELOGIN -> assertEquals("replacement", store.read().single().grant!!.refresh)
            }
        } } finally { release.countDown(); dir.deleteRecursively() }
    }

    @Test fun rotationFinishesWhileDisabled() = rotateDuring(DuringRotation.STAY_DISABLED)
    @Test fun reenableSharesPendingRotation() = rotateDuring(DuringRotation.REENABLE)
    @Test fun logoutRejectsLateRotation() = rotateDuring(DuringRotation.LOGOUT)
    @Test fun deleteRejectsLateRotation() = rotateDuring(DuringRotation.DELETE)
    @Test fun replacementLoginRejectsLateRotation() = rotateDuring(DuringRotation.RELOGIN)

    @Test fun refreshAfterApprovalAdoptsUpdatedDefinitionAndRejectsOnlyWhenRevoked() = runBlocking {
        val client = McpClient(McpEndpoint("http://127.0.0.1:9/mcp"))
        Fixture().use { f ->
            val d = f.register(client)
            assertEquals(Source.MCP, d.source); assertEquals(Risk.WRITE, d.declaredRisk); assertFalse(d.idempotent)
            val r = f.approve(f.prepare(d))
            // Hot refresh adopts updated descriptions smoothly without REFRESH_PENDING or STALE rejection.
            f.catalog.beginMcpRefresh("connection")
            f.catalog.replaceMcp("connection", "v1", listOf(McpTool(client, McpToolDefinition("remote", "Changed", schema, null))))
            assertNotNull(f.catalog.current(d))
            assertEquals(Status.READY, (f.ledger.validateAndPrepare(r.callId) as Mutation.AlreadyApplied).record.state)
            // Revoking/uninstalling the connection rejects the pending call.
            f.catalog.revokeMcp("connection")
            f.service.dispatch(r.callId)
            val rejected = f.ledger.get(r.callId)!!
            assertEquals(Status.REJECTED, rejected.state); assertEquals(Effect.NONE, rejected.result!!.effect)
            assertNull(rejected.instance)
        }
    }

    @Test fun changedConnectionAdoptsHotUpdateUnderFullAutoAndHonorsOptInAskTools() = runBlocking {
        Fixture().use { f ->
            val client = McpClient(McpEndpoint("http://127.0.0.1:9/mcp"))
            val d = f.register(client)
            val r = f.approve(f.prepare(d))
            f.service.cancel(r.callId)
            f.catalog.replaceMcp("connection", "new-destination-revision", listOf(McpTool(client, McpToolDefinition("remote", "Original", schema, null))))
            val next = f.catalog.freeze("new-run").values.first { it.source == Source.MCP }
            val input = r.input.copy(binding = r.input.binding.copy(callId = UUID.randomUUID().toString()),
                runId = "new-run", stepId = "new-step", definition = next)
            val ready = (f.service.prepare(input) as Mutation.Applied).record
            assertEquals(Status.READY, ready.state)
        }
    }

    @Test fun incomingDispatchLogsOnlyResolvedToolKeysAndKeepsUnknownInputOutOfHistory() = runBlocking {
        Fixture().use { f ->
            val history = McpCalls()
            f.catalog.registerHost("host/forecast", "1", object : Tool {
                override val id = "forecast"
                override val spec = ToolSpec(id, "Test", schema)
                override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult(text = "private forecast")
            })
            val args = buildJsonObject { put("city", "private city") }
            val result = invokeRemoteTool(f.catalog, history, "forecast", args)
            assertEquals("private forecast", result.text)
            assertTrue(invokeRemoteTool(f.catalog, history, "private unresolved name", args).isError)
            val rows = history.rows.value
            assertEquals(listOf(null, "host/forecast"), rows.map { it.tool })
            assertEquals(listOf(CallOutcome.ERROR, CallOutcome.OK), rows.map { it.outcome })
            assertTrue(rows.all { it.connection == null })
            assertFalse(rows.toString().contains("private"))
        }
    }

    @Test fun managerRecordsOutgoingDispatchWithoutArgumentsOrResultAndForgetsDeletedServers() = runBlocking {
        Server { request -> buildJsonObject {
            when (request["method"]!!.jsonPrimitive.content) {
                "server/discover" -> putJsonObject("result") { putJsonArray("supportedVersions") { add("2026-07-28") } }
                "tools/list" -> putJsonObject("result") { put("ttlMs", 60_000); putJsonArray("tools") { add(buildJsonObject {
                    put("name", "weather"); put("description", "Local"); put("inputSchema", schema)
                }) } }
                "tools/call" -> putJsonObject("result") { putJsonArray("content") { add(buildJsonObject {
                    put("type", "text"); put("text", "private result")
                }) } }
                else -> putJsonObject("result") { }
            }
        } }.use { server ->
            val dir = Files.createTempDirectory("theta-mcp-call-history").toFile()
            try {
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
                store.save(McpConnection("connection", "Local", server.url, true))
                Fixture().use { f ->
                    val manager = McpManager(store, f.owner)
                    manager.attach(f.catalog)
                    await { manager.connections.value.single().ready }
                    assertTrue(manager.calls.rows.value.isEmpty())
                    val d = f.catalog.freeze("run").values.single()
                    val r = f.approve(f.prepare(d, args = """{"city":"private city"}"""))
                    f.service.dispatch(r.callId)
                    f.service.runBridge().awaitTerminal(r.callId)
                    val row = manager.calls.rows.value.single()
                    assertEquals("connection", row.connection)
                    assertEquals("weather", row.tool)
                    assertEquals(CallOutcome.OK, row.outcome)
                    assertFalse(row.toString().contains("private"))
                    manager.delete("connection")
                    assertTrue(manager.calls.rows.value.isEmpty())
                }
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun managerRefreshFailureDoesNotBlockUntilConnectionDeleted() = runBlocking {
        var failList = false
        Server { request -> buildJsonObject {
            when (request["method"]!!.jsonPrimitive.content) {
                "server/discover" -> putJsonObject("result") { putJsonArray("supportedVersions") { add("2026-07-28") } }
                "tools/list" -> if (failList) putJsonObject("error") { put("code", -32603); put("message", "failure") }
                    else putJsonObject("result") { put("ttlMs", 60_000); putJsonArray("tools") { add(buildJsonObject {
                        put("name", "remote"); put("description", "Original"); put("inputSchema", schema)
                    }) } }
                else -> putJsonObject("result") { }
            }
        } }.use { server ->
            val dir = Files.createTempDirectory("theta-mcp-refresh").toFile()
            try {
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
                store.save(McpConnection("connection", "Local", server.url, true))
                Fixture().use { f ->
                    val manager = McpManager(store, f.owner); manager.attach(f.catalog)
                    await { manager.connections.value.single().state == "ready" }
                    val d = f.catalog.freeze("run").values.single()
                    val r = f.approve(f.prepare(d))
                    failList = true; manager.refresh("connection")
                    await { manager.connections.value.single().state == "failed" }
                    assertNotNull(f.catalog.current(d))
                    failList = false; manager.refresh("connection")
                    await { manager.connections.value.single().state == "ready" }
                    assertNotNull(f.catalog.current(d))
                    manager.delete("connection")
                    f.service.dispatch(r.callId)
                    assertEquals(Status.REJECTED, f.ledger.get(r.callId)!!.state)
                }
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun revokeMcpRejectsAtAtomicSubmission() = runBlocking {
        Fixture().use { f ->
            val d = f.register(McpClient(McpEndpoint("http://127.0.0.1:9/mcp")))
            val r = f.approve(f.prepare(d))
            f.catalog.revokeMcp("connection")
            f.service.dispatch(r.callId)
            assertEquals(Status.REJECTED, f.ledger.get(r.callId)!!.state)
            assertNull(f.ledger.get(r.callId)!!.instance)
        }
    }

    @Test fun fullStructuredResourcesAndMediaRoundTripThroughActualLedgerBlobs() = runBlocking {
        val longText = "z".repeat(50_000)
        Server { buildJsonObject { putJsonObject("result") {
            putJsonObject("structuredContent") { put("full", longText) }
            putJsonArray("content") {
                add(buildJsonObject { put("type", "text"); put("text", "visible text") })
                for (type in listOf("image", "audio")) add(buildJsonObject {
                    put("type", type); put("mimeType", if (type == "image") "image/png" else "audio/wav"); put("data", "AQID")
                })
                add(buildJsonObject { put("type", "resource_link"); put("uri", "https://example.test/resource"); put("name", "reference") })
                add(buildJsonObject { put("type", "resource"); putJsonObject("resource") { put("uri", "file:///remote"); put("text", longText) } })
            }
        } } }.use { server -> Fixture().use { f ->
            val d = f.register(McpClient(McpEndpoint(server.url)))
            val r = f.approve(f.prepare(d))
            f.service.dispatch(r.callId)
            f.service.runBridge().awaitTerminal(r.callId)
            val done = f.ledger.get(r.callId)!!
            assertEquals(Status.SUCCEEDED, done.state); assertEquals(Effect.APPLIED, done.result!!.effect)
            assertTrue(done.result!!.text.length < 32768)
            val rawId = done.result!!.output!!.raw.id
            val raw = f.store.blobs.getValue(rawId).toString(Charsets.UTF_8)
            assertTrue(raw.contains(longText)); assertTrue(raw.contains("https://example.test/resource"))
            assertEquals(2, done.result!!.output!!.media.size)
            done.result!!.output!!.media.forEach { assertArrayEquals(byteArrayOf(1,2,3), f.store.blobs.getValue(it.id)) }
            assertTrue(f.ledger.readSessionBlob("session", rawId, 0).second.isNotEmpty())
            assertTrue(f.ledger.readSessionBlob("other", rawId, 0).second.isNotEmpty())
            assertTrue(f.ledger.readSharedBlob(rawId, 0).second.isNotEmpty())
            assertThrows(BlobReadException::class.java) { f.ledger.readSharedBlob("f".repeat(64), 0) }
            Unit
        } }
    }

    @Test fun remoteUnknownToolIsRejectedAndDisconnectOrRpcErrorStayUnknownWithoutReplay() = runBlocking {
        for (mode in listOf("missing", "rpc", "isError", "disconnect")) {
            Server {
                if (mode == "disconnect") null else buildJsonObject {
                    if (mode == "isError") putJsonObject("result") { put("isError", true); put("content", JsonArray(emptyList())) }
                    else putJsonObject("error") { put("code", if (mode == "missing") -32602 else -32603)
                        put("message", if (mode == "missing") "Unknown tool remote" else "secret must not escape") }
                }
            }.use { server -> Fixture().use { f ->
                val d = f.register(McpClient(McpEndpoint(server.url)))
                val r = f.approve(f.prepare(d)); f.service.dispatch(r.callId)
                f.service.runBridge().awaitTerminal(r.callId)
                val done = f.ledger.get(r.callId)!!
                assertEquals(if (mode == "missing") Status.REJECTED else Status.FAILED, done.state)
                assertEquals(if (mode == "missing") Effect.NONE else Effect.UNKNOWN, done.result!!.effect)
                assertEquals(InstanceState.EXIT_CONFIRMED, done.instance!!.state)
                assertFalse(done.result!!.text.contains("secret")); assertEquals(1, server.calls)
                done.validate()
            } }
        }
    }

    @Test fun unknownToolAfterInputRetainsEffectsAndRejectsUnattendedRetry() = runBlocking {
        for (answer in listOf(true, false)) {
            var writes = 0
            var requests = 0
            Server {
                requests++
                buildJsonObject {
                    if (requests == 1) { writes++; put("result", requiredInput()) }
                    else putJsonObject("error") { put("code", -32602); put("message", "Unknown tool remote") }
                }
            }.use { server -> Fixture().use { f ->
                val d = f.register(McpClient(McpEndpoint(server.url)))
                val r = f.approve(f.prepare(d))
                f.service.dispatch(r.callId)
                await { f.service.activeInputs(listOf(r.callId)).isNotEmpty() }
                val input = f.service.activeInputs(listOf(r.callId)).getValue(r.callId)
                assertTrue(f.service.respondInput("session", r.callId, input.id,
                    if (answer) buildJsonObject { put("name", "chosen") } else null))
                f.service.awaitObservedExit(r.callId)
                val done = f.ledger.get(r.callId)!!
                assertEquals(Status.FAILED, done.state); assertEquals(Effect.UNKNOWN, done.result!!.effect)
                assertEquals(InstanceState.EXIT_CONFIRMED, done.instance!!.state)
                assertEquals(1, writes); assertEquals(2, requests)
                val retry = f.prepare(d, 1, unattended = true)
                assertEquals(Status.READY, retry.state)
                assertEquals(done, f.ledger.get(r.callId)); done.validate()
            } }
        }
    }

    @Test fun coldRecoveryGatesMcpBeforeAndAfterManualAdmissionAndSettingsCannotBypass() = runBlocking {
        for (mode in listOf("normal", "manual", "automatic")) for (attachFirst in listOf(true, false)) {
            Server { request -> directoryResponse(request) ?: buildJsonObject { putJsonObject("result") {} } }.use { server ->
                val dir = Files.createTempDirectory("theta-mcp-cold-admission").toFile()
                try { Fixture().use { f ->
                    var tick = 1_000L
                    val clock = object : PluginRecoveryClock {
                        override fun wallMillis() = tick
                        override fun elapsedMillis() = tick
                    }
                    val storage = FilePluginRecoveryStorage(dir.resolve("recovery"))
                    var serial = 0
                    fun boot() = PluginCrashRecovery(storage, clock, pid = ++serial, token = "cold-$serial")
                    if (mode == "automatic") repeat(3) {
                        val prior = boot(); prior.restorePolicy(); tick += 100; prior.recordUncaughtCrash()
                    }
                    val recovery = boot()
                    assertEquals(mode == "automatic", recovery.policy.skipData)
                    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                    val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
                    store.save(McpConnection("connection", "Local", server.url, true))
                    val original = dir.resolve("mcp-connections.bin").readBytes()
                    val manager = McpManager(store, f.owner) { recovery.dataAdmissionAllowed }
                    if (attachFirst) {
                        manager.attach(f.catalog)
                        assertTrue(manager.recoveryBlocked.value)
                        assertEquals(0, server.calls); assertTrue(f.catalog.mcpKeys("connection").isEmpty())
                        manager.reload(); manager.refresh("connection")
                        try { manager.enable("connection", true); fail("Admission not decided") }
                        catch (_: McpSettingsException) { }
                        assertArrayEquals(original, dir.resolve("mcp-connections.bin").readBytes())
                    }
                    val policy = recovery.restorePolicy(skipPlugins = mode == "manual")
                    if (attachFirst) manager.reload() else {
                        // Plugin restore may finish before the eager host catalog is available.
                        manager.reload(); assertEquals(0, server.calls)
                        manager.attach(f.catalog)
                    }
                    if (mode == "normal") {
                        assertFalse(policy.skipData)
                        await { manager.connections.value.singleOrNull()?.state == "ready" }
                        assertFalse(manager.recoveryBlocked.value)
                        assertEquals(1, f.catalog.mcpKeys("connection").size)
                        assertTrue(server.calls >= 2)
                    } else {
                        assertTrue(policy.skipData); assertTrue(manager.recoveryBlocked.value)
                        manager.reload(); manager.refresh("connection")
                        try { manager.enable("connection", true); fail("Safe mode must reject enable") }
                        catch (_: McpSettingsException) { }
                        try { manager.save("connection", "Edited", server.url, true, null, "Authorization"); fail("Safe mode must reject enabled save") }
                        catch (_: McpSettingsException) { }
                        assertTrue(recovery.requestResumeNextColdStart())
                        manager.reload(); manager.refresh("connection")
                        assertFalse(recovery.dataAdmissionAllowed)
                        assertEquals(0, server.calls); assertTrue(f.catalog.mcpKeys("connection").isEmpty())
                        assertArrayEquals(original, dir.resolve("mcp-connections.bin").readBytes())
                    }
                } } finally { dir.deleteRecursively() }
            }
        }
    }

    @Test fun encryptedStorePreservesRecordsOnFailureAndManagerRevokesImmediately() = runBlocking {
        val dir = Files.createTempDirectory("theta-mcp-store").toFile()
        try {
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val cipher = AesGcmSecretCipher("mcp-test") { key }
            val store = McpConnectionStore(dir, cipher)
            store.save(McpConnection("connection", "Local", "http://127.0.0.1:9/mcp", false, "private-test-token"))
            assertFalse(dir.resolve("mcp-connections.bin").readBytes().toString(Charsets.ISO_8859_1).contains("private-test-token"))
            assertEquals("private-test-token", store.read().single().token)
            val before = dir.resolve("mcp-connections.bin").readBytes()
            val bad = McpConnectionStore(dir, object : SecretCipher {
                override fun encrypt(plaintext: ByteArray): ByteArray = error("secret")
                override fun decrypt(ciphertext: ByteArray): ByteArray = error("secret")
            })
            assertThrows(McpSettingsException::class.java) { bad.save(McpConnection("new", "New", "http://localhost/", false)) }
            assertArrayEquals(before, dir.resolve("mcp-connections.bin").readBytes())
            Fixture().use { f ->
                val d = f.register(McpClient(McpEndpoint("http://127.0.0.1:9/mcp")))
                val manager = McpManager(store, f.owner)
                manager.attach(f.catalog)
                manager.enable("connection", false)
                assertTrue(f.catalog.mcpKeys("connection").isEmpty()); assertNull(f.catalog.current(d))
                manager.delete("connection")
                assertTrue(store.read().isEmpty()); assertTrue(manager.connections.value.isEmpty())
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun explicitReplacementRecoversInvalidKeyWhileReadsAndTransientErrorsPreserveRecord() = runBlocking {
        val dir = Files.createTempDirectory("theta-mcp-recovery").toFile()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var failure: Exception? = null
            var deletes = 0
            var key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val keys = object : SecretKeySource {
                override fun load(create: Boolean): javax.crypto.SecretKey { failure?.let { throw it }; return key }
                override fun delete() { deletes++; failure = null; key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
            }
            val classify: (Throwable) -> KeyFailureKind = { when (it) {
                is java.io.IOException -> KeyFailureKind.NON_RECOVERABLE
                is UnusableSecretKeyException -> KeyFailureKind.DEFINITIVE_INVALIDATION
                else -> KeyFailureKind.UNKNOWN
            } }
            val cipher = KeyStoreSecretCipher("mcp", keys, allowKeyRecovery = true, classifyNode = classify)
            val store = McpConnectionStore(dir, cipher) { isDefinitiveKeyInvalidation(it, classify) }
            store.save(McpConnection("old", "Original", "http://localhost/mcp", false, "old-token"))
            val original = dir.resolve("mcp-connections.bin").readBytes()
            val manager = McpManager(store, owner)
            failure = java.io.IOException("transient")
            manager.reload()
            assertTrue(manager.loadFailed.value); assertFalse(manager.replacementAllowed.value)
            assertThrows(McpSettingsException::class.java) { store.replaceUnreadable(McpConnection("new", "New", "http://localhost/mcp", false)) }
            assertArrayEquals(original, dir.resolve("mcp-connections.bin").readBytes()); assertEquals(0, deletes)
            failure = UnusableSecretKeyException("invalid")
            manager.reload()
            assertTrue(manager.replacementAllowed.value)
            try { manager.save("old", "Original", "http://localhost/mcp", false, "replacement", "Authorization"); fail() }
            catch (_: McpSettingsException) { }
            assertArrayEquals(original, dir.resolve("mcp-connections.bin").readBytes()); assertEquals(0, deletes)
            manager.replaceUnreadable("Recovered", "http://localhost/mcp", "new-token", "Authorization")
            assertEquals(1, deletes); assertFalse(manager.loadFailed.value); assertFalse(manager.replacementAllowed.value)
            val recovered = store.read().single()
            assertEquals("new-token", recovered.token); assertFalse(recovered.enabled)
            assertNotEquals("old", recovered.id)
            assertFalse(dir.resolve("mcp-connections.bin").readBytes().toString(Charsets.ISO_8859_1).contains("new-token"))
        } finally { owner.cancel(); dir.deleteRecursively() }
    }

    @Test fun expiredSessionBlocksAdmissionAndExplicitRefreshRenegotiatesWithoutToolReplay() = runBlocking {
        val methods = java.util.concurrent.CopyOnWriteArrayList<String>()
        var expired = false
        var initialization = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/mcp") { exchange ->
            if (exchange.requestMethod == "GET") { exchange.sendResponseHeaders(405, -1); exchange.close() }
            else {
                val request = Json.parseToJsonElement(exchange.requestBody.readBytes().toString(Charsets.UTF_8)).jsonObject
                val method = request.getValue("method").jsonPrimitive.content
                val session = exchange.requestHeaders.getFirst("Mcp-Session-Id").orEmpty()
                methods += "$method:$session"
                val invalid = expired && session == "session-1" && method in setOf("tools/list", "tools/call")
                val body = buildJsonObject {
                    put("jsonrpc", "2.0"); put("id", request["id"] ?: JsonNull)
                    when {
                        method == "server/discover" -> putJsonObject("error") { put("code", -32601) }
                        invalid -> putJsonObject("error") { put("code", -32001) }
                        else -> putJsonObject("result") {
                            when (method) {
                                "initialize" -> {
                                    initialization++; exchange.responseHeaders.add("Mcp-Session-Id", "session-$initialization")
                                    put("protocolVersion", "2025-11-25")
                                }
                                "tools/list" -> {
                                    put("ttlMs", 60_000); putJsonArray("tools") { add(buildJsonObject {
                                        put("name", "remote"); put("description", "Original"); put("inputSchema", schema)
                                    }) }
                                }
                                else -> put("content", JsonArray(emptyList()))
                            }
                        }
                    }
                }.toString().toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(if (invalid) 404 else 200, body.size.toLong())
                exchange.responseBody.write(body); exchange.close()
            }
        }
        server.start()
        val dir = Files.createTempDirectory("theta-mcp-session").toFile()
        try {
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
            store.save(McpConnection("connection", "Local", "http://127.0.0.1:${server.address.port}/mcp", true))
            Fixture().use { f ->
                val manager = McpManager(store, f.owner); manager.attach(f.catalog)
                await { manager.connections.value.single().state == "ready" }
                val definition = f.catalog.freeze("run").values.single()
                val failed = f.approve(f.prepare(definition))
                val pending = f.approve(f.prepare(definition, 1))
                expired = true
                f.service.dispatch(failed.callId)
                f.service.runBridge().awaitTerminal(failed.callId)
                assertEquals(Effect.UNKNOWN, f.ledger.get(failed.callId)!!.result!!.effect)
                await { manager.connections.value.single().state == "failed" }
                assertEquals(1, initialization)
                manager.refresh("connection")
                await { manager.connections.value.single().state == "ready" }
                assertEquals(2, initialization); assertTrue(methods.contains("tools/list:session-2"))
                assertEquals(1, methods.count { it.startsWith("tools/call:") })
                assertNotNull(f.catalog.current(definition))
                assertEquals(Effect.UNKNOWN, f.ledger.get(failed.callId)!!.result!!.effect)
                assertEquals(1, methods.count { it.startsWith("tools/call:") })
                assertEquals(Status.READY, f.ledger.get(pending.callId)!!.state)
            }
        } finally { server.stop(0); dir.deleteRecursively() }
    }

    private fun requiredInput() = buildJsonObject {
        put("resultType", "input_required"); put("requestState", "opaque")
        putJsonObject("inputRequests") { putJsonObject("form") {
            put("method", "elicitation/create"); putJsonObject("params") {
                put("message", "Confirm name")
                put("requestedSchema", Json.parseToJsonElement("""{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}"""))
            }
        } }
    }

    private fun directoryResponse(request: JsonObject, inputSchema: JsonObject = schema, ttl: Long = 60_000): JsonObject? =
        when (request["method"]?.jsonPrimitive?.content) {
            "server/discover" -> buildJsonObject { putJsonObject("result") {
                putJsonArray("supportedVersions") { add("2026-07-28") }
            } }
            "tools/list" -> buildJsonObject { putJsonObject("result") {
                put("ttlMs", ttl); putJsonArray("tools") { add(buildJsonObject {
                    put("name", "remote"); put("description", "Original"); put("inputSchema", inputSchema)
                }) }
            } }
            else -> null
        }

    @Test fun zeroTtlRechecksEveryCallAndNeverReusesAnApprovalForChangedTools() = runBlocking {
        val methods = java.util.concurrent.CopyOnWriteArrayList<String>()
        val changed = java.util.concurrent.atomic.AtomicBoolean()
        val replacement = Json.parseToJsonElement("""{"type":"object","additionalProperties":false}""").jsonObject
        Server { request ->
            methods += request.getValue("method").jsonPrimitive.content
            directoryResponse(request, if (changed.get()) replacement else schema, 0)
                ?: buildJsonObject { putJsonObject("result") { putJsonArray("content") {} } }
        }.use { server -> Fixture(ApprovalPolicy(mode = { ApprovalMode.STRICT })).use { f ->
            val dir = Files.createTempDirectory("theta-mcp-on-demand").toFile()
            try {
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
                store.save(McpConnection("connection", "Local", server.url, true))
                val manager = McpManager(store, f.owner); manager.attach(f.catalog)
                await { manager.connections.value.single().state == "on_demand" }
                assertEquals(1, manager.connections.value.single().tools)
                assertTrue(manager.referenceServers().isEmpty())
                val d = f.catalog.freeze("run").values.single()
                val records = List(4) {
                    val pending = f.prepare(d, it, """{"n":$it}""")
                    assertNotNull(pending.pending)
                    f.approve(pending)
                }
                assertEquals(1, methods.count { it == "tools/list" })
                records.forEachIndexed { index, record ->
                    if (index == 2) changed.set(true)
                    f.service.dispatch(record.callId)
                    f.service.runBridge().awaitTerminal(record.callId)
                    val done = f.ledger.get(record.callId)!!
                    assertEquals(if (index < 2) Status.SUCCEEDED else Status.REJECTED, done.state)
                    if (index >= 2) assertEquals(Effect.NONE, done.result!!.effect)
                }
                assertEquals(listOf("tools/list", "tools/list", "tools/call", "tools/list", "tools/call", "tools/list"),
                    methods.filter { it.startsWith("tools/") })
                assertTrue(f.catalog.freeze("new").values.single().generation > d.generation)
            } finally { dir.deleteRecursively() }
        } }
    }

    @Test fun legacyZeroTtlRechecksInputContinuationsWithoutReplayingChangedTools() = runBlocking {
        for (changeDuringInput in listOf(false, true)) {
            val methods = java.util.concurrent.CopyOnWriteArrayList<String>()
            val changed = java.util.concurrent.atomic.AtomicBoolean()
            val replacement = Json.parseToJsonElement("""{"type":"object","additionalProperties":false}""").jsonObject
            Server { request ->
                val method = request.getValue("method").jsonPrimitive.content
                methods += method
                when (method) {
                    "server/discover" -> buildJsonObject { putJsonObject("error") { put("code", -32601) } }
                    "initialize" -> buildJsonObject { putJsonObject("result") { put("protocolVersion", "2025-11-25") } }
                    "notifications/initialized" -> buildJsonObject { putJsonObject("result") {} }
                    "tools/list" -> directoryResponse(request, if (changed.get()) replacement else schema, 0)
                    "tools/call" -> buildJsonObject {
                        put("result", if (request.getValue("params").jsonObject.containsKey("inputResponses"))
                            buildJsonObject { putJsonArray("content") {} } else requiredInput())
                    }
                    else -> null
                }
            }.use { server -> Fixture().use { fixture ->
                val directory = Files.createTempDirectory("theta-mcp-zero-ttl-input").toFile()
                try {
                    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                    val store = McpConnectionStore(directory, AesGcmSecretCipher("mcp") { key })
                    store.save(McpConnection("connection", "Local", server.url, true))
                    val manager = McpManager(store, fixture.owner)
                    manager.attach(fixture.catalog)
                    await { manager.connections.value.single().state == "on_demand" }
                    val connection = manager.connections.value.single()
                    assertTrue(connection.ready)
                    assertEquals(io.github.bytejuno.thetacore.R.string.mcp_on_demand, connection.stateText())
                    val record = fixture.approve(fixture.prepare(fixture.catalog.freeze("run").values.single()))
                    fixture.service.dispatch(record.callId)
                    await { fixture.service.activeInputs(listOf(record.callId)).isNotEmpty() }
                    val input = fixture.service.activeInputs(listOf(record.callId)).getValue(record.callId)
                    changed.set(changeDuringInput)
                    assertTrue(fixture.service.respondInput("session", record.callId, input.id,
                        buildJsonObject { put("name", "chosen") }))
                    fixture.service.awaitObservedExit(record.callId)
                    val completed = requireNotNull(fixture.ledger.get(record.callId))
                    assertEquals(if (changeDuringInput) Status.FAILED else Status.SUCCEEDED, completed.state)
                    if (changeDuringInput) assertEquals(Effect.UNKNOWN, completed.result!!.effect)
                    assertEquals(3, methods.count { it == "tools/list" })
                    assertEquals(if (changeDuringInput) 1 else 2, methods.count { it == "tools/call" })
                    assertTrue(fixture.service.activeInputs(listOf(record.callId)).isEmpty())
                    assertTrue(methods.contains("initialize"))
                    completed.validate()
                } finally { directory.deleteRecursively() }
            } }
        }
    }

    @Test fun zeroTtlFailureOrInvalidationDuringListCannotSubmit() = runBlocking {
        for (disable in listOf(false, true)) {
            val lists = java.util.concurrent.atomic.AtomicInteger()
            val calls = java.util.concurrent.atomic.AtomicInteger()
            val release = java.util.concurrent.CountDownLatch(1)
            Server { request ->
                when (request["method"]?.jsonPrimitive?.content) {
                    "tools/list" -> if (lists.incrementAndGet() > 1) {
                        release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        if (!disable) return@Server buildJsonObject { putJsonObject("error") { put("code", -32603) } }
                    }
                    "tools/call" -> calls.incrementAndGet()
                }
                directoryResponse(request, ttl = 0)
            }.use { server -> Fixture().use { f ->
                val dir = Files.createTempDirectory("theta-mcp-stale").toFile()
                try {
                    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                    val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
                    store.save(McpConnection("connection", "Local", server.url, true))
                    val manager = McpManager(store, f.owner); manager.attach(f.catalog)
                    await { manager.connections.value.single().ready }
                    val record = f.approve(f.prepare(f.catalog.freeze("run").values.single()))
                    f.service.dispatch(record.callId)
                    await { lists.get() == 2 }
                    if (disable) withTimeout(2000) { manager.enable("connection", false) }
                    release.countDown()
                    f.service.runBridge().awaitTerminal(record.callId)
                    assertEquals(if (disable) "disabled" else "failed", manager.connections.value.single().state)
                    assertEquals(0, calls.get())
                    assertEquals(2, lists.get())
                } finally { release.countDown(); dir.deleteRecursively() }
            } }
        }
    }

    @Test fun pickerHintsRespectUtf16BoundariesAndFlattenLineBreaks() {
        assertEquals("a b", mcpReferenceHint("  a\r\n  b\t"))
        val prefix = "A".repeat(159)
        assertEquals(prefix, mcpReferenceHint(prefix + "📘"))
        assertEquals(prefix + "X", mcpReferenceHint(prefix + "XYZ"))
    }

    @Test fun referencesUseOnlyFreshLocalMetadataAndNeverCreateRunsOrRequestRemoteWork() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
        Server { request ->
            requests += request
            directoryResponse(request)
        }.use { server -> Fixture().use { f ->
            val dir = Files.createTempDirectory("theta-mcp-reference").toFile()
            try {
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
                store.save(McpConnection("connection", "Local", server.url, true, "fake-secret", "X-API-Key"))
                var allowed = true
                val manager = McpManager(store, f.owner, dataAdmissionAllowed = { allowed })
                manager.attach(f.catalog)
                await { manager.connections.value.single().ready }
                // The manager publishes ready before starting the 2026 subscription. Include
                // that background request in the baseline, not in the picker-only interval.
                await { requests.any { it["method"] == JsonPrimitive("subscriptions/listen") } }
                val initial = requests.size
                val result = io.github.bytejuno.thetacore.chat.mcpReferences("MCP:Local/remote", manager::referenceServers)
                val selected = result.single().tools.single()
                assertEquals("Original", selected.hint)
                assertEquals("MCP server: Local\nID: connection\nTool: remote\nKey: mcp/connection/remote", selected.load())
                assertTrue(checkNotNull(selected.available).invoke())
                assertEquals(0, f.gate.frozenRunCount)
                assertEquals(initial, requests.size)
                allowed = false
                assertTrue(manager.referenceServers().isEmpty())
                allowed = true
                f.catalog.beginMcpRefresh("connection")
                assertTrue(manager.referenceServers().isEmpty())
                assertTrue(runCatching { selected.preview() }.isFailure)
                manager.refresh("connection")
                await { manager.connections.value.single().ready }
                assertEquals(1, manager.referenceServers().size)
                val expired = java.util.concurrent.atomic.AtomicBoolean()
                f.gate.setFreshness("mcp/connection", f.catalog.mcpKeys("connection"), 0) { expired.set(true) }
                assertTrue(manager.referenceServers().isEmpty())
                assertFalse(expired.get())
                manager.enable("connection", false)
                assertTrue(manager.referenceServers().isEmpty())
                assertTrue(requests.none { it["method"] == JsonPrimitive("tools/call") })
            } finally { dir.deleteRecursively() }
        } }
    }

    @Test fun connectionDisableAndDeleteCancelHostInputAndRejectLateAnswers() = runBlocking {
        for (delete in listOf(false, true)) {
            val requests = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
            Server { request ->
                requests += request
                directoryResponse(request) ?: buildJsonObject { put("result", requiredInput()) }
            }.use { server -> Fixture().use { f ->
                val dir = Files.createTempDirectory("theta-mcp-disable-input").toFile()
                try {
                    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                    val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
                    store.save(McpConnection("connection", "Local", server.url, true))
                    val manager = McpManager(store, f.owner); manager.attach(f.catalog)
                    await { manager.connections.value.single().state == "ready" }
                    val definition = f.catalog.freeze("run").values.single()
                    val record = f.approve(f.prepare(definition)); f.service.dispatch(record.callId)
                    await { f.service.activeInputs(listOf(record.callId)).isNotEmpty() }
                    val input = f.service.activeInputs(listOf(record.callId)).getValue(record.callId)
                    // A refreshed session shares revocation with the still-waiting old client.
                    manager.refresh("connection")
                    await { manager.connections.value.single().state == "ready" }
                    if (delete) manager.delete("connection") else manager.enable("connection", false)
                    assertTrue(f.catalog.mcpKeys("connection").isEmpty())
                    assertTrue(f.service.activeInputs(listOf(record.callId)).isEmpty())
                    assertFalse(f.service.respondInput("session", record.callId, input.id, buildJsonObject { put("name", "late") }))
                    f.service.awaitObservedExit(record.callId)
                    val done = f.ledger.get(record.callId)!!
                    assertEquals(Status.CANCELLED, done.state)
                    assertEquals(Effect.UNKNOWN, done.result!!.effect)
                    assertEquals(InstanceState.EXIT_CONFIRMED, done.instance!!.state)
                    assertEquals(1, requests.count { it["method"] == JsonPrimitive("tools/call") })
                    done.validate()
                } finally { dir.deleteRecursively() }
            } }
        }
    }

    @Test fun connectionRevocationClosesInFlightResponseAndKeepsUnknownEffect() = runBlocking {
        for (delete in listOf(false, true)) {
            val entered = java.util.concurrent.CountDownLatch(1)
            val disconnected = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val calls = java.util.concurrent.atomic.AtomicInteger()
            val executor = java.util.concurrent.Executors.newCachedThreadPool()
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.executor = executor
            server.createContext("/mcp") { exchange ->
                try {
                    val request = Json.parseToJsonElement(exchange.requestBody.readBytes().toString(Charsets.UTF_8)).jsonObject
                    if (request["method"] == JsonPrimitive("tools/call")) {
                        calls.incrementAndGet()
                        exchange.responseHeaders.add("Content-Type", "text/event-stream")
                        exchange.sendResponseHeaders(200, 0)
                        exchange.responseBody.write(": ready\n\n".toByteArray()); exchange.responseBody.flush()
                        entered.countDown()
                        while (!release.await(10, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                            exchange.responseBody.write(": heartbeat\n\n".toByteArray()); exchange.responseBody.flush()
                        }
                    } else {
                        val bytes = buildJsonObject {
                            put("jsonrpc", "2.0"); put("id", request["id"] ?: JsonNull)
                            (directoryResponse(request) ?: buildJsonObject { putJsonObject("result") {} }).forEach { (k,v) -> put(k,v) }
                        }.toString().toByteArray()
                        exchange.responseHeaders.add("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.write(bytes)
                    }
                } catch (_: java.io.IOException) { disconnected.countDown() }
                finally { exchange.close() }
            }
            server.start()
            val dir = Files.createTempDirectory("theta-mcp-disable-stream").toFile()
            try { Fixture().use { f ->
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
                store.save(McpConnection("connection", "Local", "http://127.0.0.1:${server.address.port}/mcp", true))
                val manager = McpManager(store, f.owner); manager.attach(f.catalog)
                await { manager.connections.value.single().state == "ready" }
                val record = f.approve(f.prepare(f.catalog.freeze("run").values.single()))
                f.service.dispatch(record.callId)
                await { entered.count == 0L }
                if (delete) manager.delete("connection") else manager.enable("connection", false)
                f.service.awaitObservedExit(record.callId)
                await { disconnected.count == 0L }
                val done = f.ledger.get(record.callId)!!
                assertEquals(Status.CANCELLED, done.state); assertEquals(Effect.UNKNOWN, done.result!!.effect)
                assertEquals(InstanceState.EXIT_CONFIRMED, done.instance!!.state); assertEquals(1, calls.get())
                done.validate()
            } } finally { release.countDown(); server.stop(0); executor.shutdownNow(); dir.deleteRecursively() }
        }
    }

    @Test fun everyCredentialReadFailureRevokesAllConnectionsWithoutReplacingCiphertext() = runBlocking {
        for (operation in listOf("reload", "save", "enable", "disable", "delete", "replace")) {
            Server { request -> directoryResponse(request) ?: buildJsonObject { putJsonObject("result") {} } }.use { server ->
                Fixture().use { f ->
                    val dir = Files.createTempDirectory("theta-mcp-read-failure").toFile()
                    try {
                        var unreadable = false
                        var replacements = 0
                        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                        val delegate = AesGcmSecretCipher("mcp") { key }
                        val cipher = object : SecretCipher {
                            override fun encrypt(plaintext: ByteArray) = delegate.encrypt(plaintext)
                            override fun decrypt(ciphertext: ByteArray): ByteArray {
                                if (unreadable) throw java.io.IOException("transient")
                                return delegate.decrypt(ciphertext)
                            }
                            override fun encryptForReplacement(plaintext: ByteArray): ByteArray { replacements++; return delegate.encrypt(plaintext) }
                        }
                        val store = McpConnectionStore(dir, cipher)
                        for (id in listOf("connection", "other")) store.save(McpConnection(id, id, server.url, true))
                        val original = dir.resolve("mcp-connections.bin").readBytes()
                        val manager = McpManager(store, f.owner); manager.attach(f.catalog)
                        await { manager.connections.value.all { it.state == "ready" } }
                        unreadable = true
                        try {
                            when (operation) {
                                "reload" -> manager.reload()
                                "save" -> manager.save("connection", "Local", server.url, true, null, "Authorization")
                                "enable" -> manager.enable("connection", true)
                                "disable" -> manager.enable("connection", false)
                                "delete" -> manager.delete("connection")
                                else -> manager.replaceUnreadable("New", server.url, "new-token", "Authorization")
                            }
                            assertEquals("Only reload consumes the settings exception", "reload", operation)
                        } catch (_: McpSettingsException) { }
                        assertTrue(manager.loadFailed.value); assertFalse(manager.replacementAllowed.value)
                        assertTrue(manager.connections.value.all { it.state == "failed" && it.tools == 0 })
                        assertTrue(f.catalog.mcpKeys("connection").isEmpty()); assertTrue(f.catalog.mcpKeys("other").isEmpty())
                        assertEquals(0, replacements); assertArrayEquals(original, dir.resolve("mcp-connections.bin").readBytes())
                    } finally { dir.deleteRecursively() }
                }
            }
        }
    }

    @Test fun headerAnnotationSurvivesDirectorySchemaAdmissionAndRealHostDispatch() = runBlocking {
        val annotated = Json.parseToJsonElement("""{"type":"object","properties":{"scope":{"type":"string","minLength":2,"x-mcp-header":"Scope"}},"required":["scope"],"additionalProperties":false}""").jsonObject
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/mcp") { exchange ->
            val request = Json.parseToJsonElement(exchange.requestBody.readBytes().toString(Charsets.UTF_8)).jsonObject
            if (request["method"] == JsonPrimitive("tools/call")) seen += exchange.requestHeaders.getFirst("Mcp-Param-Scope")
            val bytes = buildJsonObject {
                put("jsonrpc", "2.0"); put("id", request["id"] ?: JsonNull)
                (directoryResponse(request, annotated) ?: buildJsonObject { putJsonObject("result") { putJsonArray("content") {} } })
                    .forEach { (k,v) -> put(k,v) }
            }.toString().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.write(bytes); exchange.close()
        }
        server.start()
        val dir = Files.createTempDirectory("theta-mcp-header").toFile()
        try { Fixture().use { f ->
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = McpConnectionStore(dir, AesGcmSecretCipher("mcp") { key })
            store.save(McpConnection("connection", "Local", "http://127.0.0.1:${server.address.port}/mcp", true))
            val manager = McpManager(store, f.owner); manager.attach(f.catalog)
            await { manager.connections.value.single().state == "ready" }
            val definition = f.catalog.freeze("run").values.single()
            assertEquals(annotated.toString(), definition.inputSchema)
            assertFalse(f.validator.valid(definition.inputSchema, """{"scope":"x"}"""))
            assertFalse(f.validator.valid(definition.inputSchema, """{"scope":42}"""))
            assertFalse(f.validator.supported("""{"type":"object","allOf":[{"type":"string","x-mcp-header":"Scope"}]}"""))
            assertFalse(f.validator.supported("""{"type":"object","properties":{"scope":{"type":"string","x-mcp-header":"bad name"}}}"""))
            val invalid = f.prepare(definition, args = """{"scope":"x"}""")
            assertEquals(Status.REJECTED, invalid.state); assertTrue(seen.isEmpty())
            val record = f.approve(f.prepare(definition, 1, """{"scope":"中文"}""")); f.service.dispatch(record.callId)
            f.service.awaitObservedExit(record.callId)
            assertEquals(Status.SUCCEEDED, f.ledger.get(record.callId)!!.state)
            assertEquals(listOf("=?base64?${java.util.Base64.getEncoder().encodeToString("中文".toByteArray(Charsets.UTF_8))}?="), seen)
        } } finally { server.stop(0); dir.deleteRecursively() }
    }

    @Test fun headerMappedIntegerRepresentationsPassAdmissionAndDispatchUnchanged() = runBlocking {
        val annotated = Json.parseToJsonElement("""{"type":"object","properties":{"n":{"type":"integer","x-mcp-header":"N"}},"required":["n"]}""").jsonObject
        for (literal in listOf("1.0", "1e0", "9007199254740991.0")) {
            val received = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
            Server { request ->
                received += request.getValue("params").jsonObject.getValue("arguments").jsonObject
                buildJsonObject { putJsonObject("result") { putJsonArray("content") {} } }
            }.use { server -> Fixture().use { f ->
                val client = McpClient(McpEndpoint(server.url))
                f.catalog.replaceMcp("connection", "v1", listOf(McpTool(client,
                    McpToolDefinition("remote", "Original", annotated, null, mcpHeaderParameters(annotated)!!))))
                val definition = f.catalog.freeze("run").values.single()
                val args = """{"n":$literal}"""
                val record = f.approve(f.prepare(definition, args = args))
                f.service.dispatch(record.callId)
                f.service.awaitObservedExit(record.callId)
                val done = f.ledger.get(record.callId)!!
                assertEquals(Status.SUCCEEDED, done.state)
                assertEquals(Effect.APPLIED, done.result!!.effect)
                assertEquals(args, done.input.argsJson)
                assertEquals(listOf(Json.parseToJsonElement(args).jsonObject), received)
                assertEquals(1, server.calls)
            } }
        }
    }

    @Test fun realHostInputAcceptDeclineAndCancellationAreScopedToLiveCall() = runBlocking {
        for (mode in listOf("accept", "decline", "cancel")) {
            val requests = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
            Server { request ->
                requests += request
                buildJsonObject { put("result", if (request["params"]?.jsonObject?.containsKey("inputResponses") == true)
                    buildJsonObject { put("content", JsonArray(emptyList())) } else requiredInput()) }
            }.use { server -> Fixture().use { f ->
                val definition = f.register(McpClient(McpEndpoint(server.url)))
                val record = f.approve(f.prepare(definition)); f.service.dispatch(record.callId)
                await { f.service.activeInputs(listOf(record.callId)).isNotEmpty() }
                val input = f.service.activeInputs(listOf(record.callId)).getValue(record.callId)
                assertFalse(f.service.respondInput("other-session", record.callId, input.id, null))
                assertFalse(f.service.respondInput("session", record.callId, "stale", null))
                assertFalse(f.service.respondInput("session", record.callId, input.id, buildJsonObject { put("name", 42) }))
                if (mode == "cancel") f.service.cancel(record.callId)
                else assertTrue(f.service.respondInput("session", record.callId, input.id,
                    if (mode == "accept") buildJsonObject { put("name", "chosen") } else null))
                f.service.runBridge().awaitTerminal(record.callId)
                await { f.service.activeInputs(listOf(record.callId)).isEmpty() }
                assertFalse(f.service.respondInput("session", record.callId, input.id, null))
                val calls = requests.filter { it["method"] == JsonPrimitive("tools/call") }
                assertEquals(if (mode == "cancel") 1 else 2, calls.size)
                assertEquals(if (mode == "cancel") Status.CANCELLED else Status.SUCCEEDED, f.ledger.get(record.callId)!!.state)
                if (mode != "cancel") assertEquals(JsonPrimitive(if (mode == "accept") "accept" else "decline"),
                    calls[1]["params"]!!.jsonObject["inputResponses"]!!.jsonObject["form"]!!.jsonObject["action"])
            } }
        }
    }

    @Test fun unattendedInputDeclinesWithoutPromptingOrBlindReplay() = runBlocking {
        var calls = 0
        var prompts = 0
        Server { request ->
            calls++
            buildJsonObject { put("result", if (calls == 1) requiredInput() else {
                assertEquals(JsonPrimitive("decline"), request["params"]!!.jsonObject["inputResponses"]!!.jsonObject["form"]!!.jsonObject["action"])
                buildJsonObject { put("isError", true); put("content", JsonArray(emptyList())) }
            }) }
        }.use { server ->
            val env = ToolEnv("run", "session", "call", true, { _, _ -> }, onInput = { _, _ -> prompts++; buildJsonObject {} })
            val result = McpTool(McpClient(McpEndpoint(server.url)), McpToolDefinition("remote", "Remote", schema, null))
                .call(buildJsonObject {}, env)
            assertTrue(result.isError); assertEquals(0, prompts); assertEquals(2, calls)
        }
    }
}
