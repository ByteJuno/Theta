package io.github.bytejuno.thetacore.remote

import io.github.bytejuno.thetacore.agent.mcp.McpServerToolDescriptor
import io.github.bytejuno.thetacore.agent.mcp.McpServerToolResult
import io.github.bytejuno.thetacore.sdk.SubagentRunResult
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.sdk.subagentRunResult
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemoteControlEndToEndTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeRemoteBackend : RemoteControlBackend {
        val sessions = linkedMapOf<String, String>()
        val streams = linkedMapOf<String, MutableSharedFlow<RemoteSessionEvent>>()
        val stoppedSessions = CopyOnWriteArrayList<String>()
        val toolCalls = CopyOnWriteArrayList<Pair<String, JsonObject>>()

        private fun flowOf(sid: String) = streams.getOrPut(sid) { MutableSharedFlow(replay = 16, extraBufferCapacity = 64) }

        override suspend fun status(): RemoteStatusSnapshot = RemoteStatusSnapshot(
            ok = true,
            activeProviderId = "openai",
            activeModelId = "gpt-5",
            toolCount = 1,
            toolNames = listOf("host/fs_read"),
            recoverySuspended = false,
        )

        override suspend fun listSessions(): List<RemoteSessionItem> =
            sessions.map { (id, title) -> RemoteSessionItem(id, title) }

        override suspend fun createSession(title: String?): RemoteSessionItem {
            val id = "sess-${sessions.size + 1}"
            sessions[id] = title.orEmpty()
            return RemoteSessionItem(id, title.orEmpty())
        }

        val targets = mutableListOf<String?>()

        override suspend fun sendMessage(targetId: String?, request: RemoteMessageRequest): RemoteRunAccepted {
            targets += targetId
            val sessionId = targetId ?: "shortcut-${targets.size}"
            val runId = "run-$sessionId"
            val stream = flowOf(sessionId)
            stream.emit(RemoteSessionEvent("started", buildJsonObject { put("runId", runId) }))
            stream.emit(RemoteSessionEvent("text_delta", buildJsonObject { put("text", "ECHO:${request.text}") }))
            stream.emit(RemoteSessionEvent("done", buildJsonObject { put("status", "completed") }))
            return RemoteRunAccepted(sessionId, runId)
        }

        override suspend fun runSubagent(templateId: String?, prompt: String, systemPrompt: String?): SubagentRunResult =
            subagentRunResult(
                sessionId = "sub-1",
                runId = "sub-run-1",
                status = SubagentStatus.COMPLETED,
                reason = "done",
                outputText = "SUB:${templateId.orEmpty()}:$prompt",
            )

        override fun subscribeSessionEvents(sessionId: String): Flow<RemoteSessionEvent> = flowOf(sessionId).asSharedFlow()

        override suspend fun stopSession(sessionId: String): Boolean {
            stoppedSessions += sessionId
            return true
        }

        override suspend fun listTools(): List<McpServerToolDescriptor> = listOf(
            McpServerToolDescriptor("host/fs_read", "Read file", buildJsonObject { put("type", "object") }),
        )

        override suspend fun callTool(name: String, arguments: JsonObject): McpServerToolResult {
            toolCalls += name to arguments
            return McpServerToolResult(
                text = "CALLED:$name",
                isError = false,
                structuredContent = buildJsonObject { put("tool", name) },
            )
        }
    }

    @Test
    fun httpSseAndMcpServerRoundTripWithOptionalTokenAuth() = runBlocking {
        val backend = FakeRemoteBackend()
        var token = ""
        val server = RemoteControlServer(backend, bearerTokenProvider = { token })
        server.start("127.0.0.1", 0)
        try {
            val baseUrl = "http://127.0.0.1:${server.boundPort}"

            // 1. Default passwordless direct connection succeeds
            val statusRes = httpRequest("GET", "$baseUrl/v1/status")
            assertEquals(200, statusRes.first)
            val statusJson = Json.parseToJsonElement(statusRes.second).jsonObject
            assertTrue(statusJson["ok"]!!.jsonPrimitive.boolean)
            assertEquals("gpt-5", statusJson["activeModelId"]!!.jsonPrimitive.content)

            // 2. Create session & list sessions
            val createRes = httpRequest("POST", "$baseUrl/v1/sessions", """{"title":"Remote Chat"}""")
            assertEquals(201, createRes.first)
            val sessionId = Json.parseToJsonElement(createRes.second).jsonObject["sessionId"]!!.jsonPrimitive.content
            val listRes = httpRequest("GET", "$baseUrl/v1/sessions")
            assertEquals(200, listRes.first)
            assertEquals(1, Json.parseToJsonElement(listRes.second).jsonObject["sessions"]!!.jsonArray.size)

            // 3. Send message and receive full SSE stream
            val msgRes = httpRequest("POST", "$baseUrl/v1/sessions/$sessionId/messages", """{"text":"hello phone"}""")
            assertEquals(202, msgRes.first)
            val sseRes = httpRequest("GET", "$baseUrl/v1/sessions/$sessionId/events")
            assertEquals(200, sseRes.first)
            assertTrue(sseRes.second.contains("event: started"))
            assertTrue(sseRes.second.contains("ECHO:hello phone"))
            assertTrue(sseRes.second.contains("event: done"))

            // 4. Stop run
            val stopRes = httpRequest("POST", "$baseUrl/v1/sessions/$sessionId/stop")
            assertEquals(200, stopRes.first)
            assertTrue(sessionId in backend.stoppedSessions)

            // 5. Direct /v1/tools/call
            val toolRes = httpRequest("POST", "$baseUrl/v1/tools/call", """{"name":"host/fs_read","arguments":{"path":"a.txt"}}""")
            assertEquals(200, toolRes.first)
            assertEquals("CALLED:host/fs_read", Json.parseToJsonElement(toolRes.second).jsonObject["text"]!!.jsonPrimitive.content)

            // 6. Built-in MCP Server JSON-RPC round-trip on /mcp
            val mcpInit = httpRequest("POST", "$baseUrl/mcp", """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2026-07-28"}}""")
            assertEquals(200, mcpInit.first)
            assertEquals("2026-07-28", Json.parseToJsonElement(mcpInit.second).jsonObject["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)

            val mcpList = httpRequest("POST", "$baseUrl/mcp", """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
            assertEquals(200, mcpList.first)
            assertEquals("host/fs_read", Json.parseToJsonElement(mcpList.second).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)

            val mcpCall = httpRequest("POST", "$baseUrl/mcp", """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"host/fs_read","arguments":{"path":"b.txt"}}}""")
            assertEquals(200, mcpCall.first)
            assertEquals("CALLED:host/fs_read", Json.parseToJsonElement(mcpCall.second).jsonObject["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

            // 7. Enable optional Bearer Token -> enforces 401 without valid token, 200 with token
            token = "secret-token-42"
            assertEquals(401, httpRequest("GET", "$baseUrl/v1/status").first)
            assertEquals(401, httpRequest("GET", "$baseUrl/v1/status", bearer = "wrong").first)
            assertEquals(200, httpRequest("GET", "$baseUrl/v1/status", bearer = "secret-token-42").first)
        } finally {
            server.stop()
        }
    }

    @Test
    fun shortcutsNeverCreateAnExplicitSessionOrReuseTheLastTarget() = runBlocking {
        val backend = FakeRemoteBackend()
        val dispatcher = RemoteIntentDispatcher({ RemoteControlConfig() }, { false }, backend)
        val command = RemoteIntentCommand(RemoteControlIntents.ACTION_SEND_MESSAGE, prompt = "hello")
        val first = dispatcher.dispatch(command)
        val second = dispatcher.dispatch(command.copy(sessionId = "  ", modelId = "other"))
        val explicit = dispatcher.dispatch(command.copy(sessionId = " existing "))
        assertTrue(first.accepted && second.accepted && explicit.accepted)
        assertFalse(first.sessionId == second.sessionId)
        assertEquals("existing", explicit.sessionId)
        assertEquals(listOf(null, null, "existing"), backend.targets)
        assertTrue(backend.sessions.isEmpty())
    }

    @Test
    fun intentDispatcherAndRuntimeCrashRecoveryWork() = runBlocking {
        val backend = FakeRemoteBackend()
        val store = FileRemoteControlConfigStore(File(tempFolder.root, "remote-control.json"))
        val runtime = RemoteControlRuntime(store, backend, lanIpDetector = { "192.168.1.88" })

        // Default open Intent execution without passphrase
        val openOutcome = runtime.intentDispatcher.dispatch(
            RemoteIntentCommand(
                action = RemoteControlIntents.ACTION_SEND_MESSAGE,
                prompt = "check battery",
            ),
        )
        assertTrue(openOutcome.accepted)
        assertEquals("message_dispatched", openOutcome.reason)

        // Direct tool call via Intent
        val toolOutcome = runtime.intentDispatcher.dispatch(
            RemoteIntentCommand(
                action = RemoteControlIntents.ACTION_CALL_TOOL,
                toolName = "host/fs_read",
                argsJson = """{"path":"demo.txt"}""",
            ),
        )
        assertTrue(toolOutcome.accepted)
        assertEquals("CALLED:host/fs_read", toolOutcome.detail)

        // Configure passphrase -> rejects missing/wrong, accepts matching
        runtime.updateConfig { it.copy(intentPassphrase = "open-sesame", httpEnabled = true, port = 18991) }
        assertTrue(runtime.state.value.running)
        assertEquals("passphrase_mismatch", runtime.intentDispatcher.dispatch(
            RemoteIntentCommand(RemoteControlIntents.ACTION_SEND_MESSAGE, prompt = "hi"),
        ).reason)
        assertTrue(runtime.intentDispatcher.dispatch(
            RemoteIntentCommand(RemoteControlIntents.ACTION_SEND_MESSAGE, prompt = "hi", passphrase = "open-sesame"),
        ).accepted)

        // Crash recovery mode stops HTTP listener and pauses Intent triggers
        runtime.setRecoverySuspended(true)
        assertFalse(runtime.state.value.running)
        assertFalse(runtime.server.isRunning)
        assertEquals("recovery_suspended", runtime.intentDispatcher.dispatch(
            RemoteIntentCommand(RemoteControlIntents.ACTION_SEND_MESSAGE, prompt = "hi", passphrase = "open-sesame"),
        ).reason)

        // Exiting crash recovery restores configured HTTP listener
        runtime.setRecoverySuspended(false)
        assertTrue(runtime.state.value.running)
        assertTrue(runtime.server.isRunning)

        runtime.updateConfig { it.copy(httpEnabled = false) }
        assertFalse(runtime.server.isRunning)
    }

    private fun httpRequest(
        method: String,
        url: String,
        body: String? = null,
        bearer: String? = null,
    ): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            if (bearer != null) setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }
}
