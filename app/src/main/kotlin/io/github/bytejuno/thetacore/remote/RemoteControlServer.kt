package io.github.bytejuno.thetacore.remote

import io.github.bytejuno.thetacore.agent.mcp.McpServerEngine
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Lightweight embedded HTTP/1.1 + SSE + MCP server built purely on JDK [ServerSocket]
 * and Kotlin coroutines (zero third-party dependencies).
 *
 * Authentication is optional per docs/DESIGN.md §10: when [bearerTokenProvider] returns blank,
 * requests pass directly without credentials; when configured, `Authorization: Bearer <token>` is enforced.
 */
internal class RemoteControlServer(
    private val backend: RemoteControlBackend,
    private val bearerTokenProvider: () -> String,
    private val serverVersion: String = "1.0.0",
) {
    private val mcpEngine = McpServerEngine(backend, serverName = "theta-host", serverVersion = serverVersion)
    private val running = AtomicBoolean(false)
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var serverScope: CoroutineScope? = null
    @Volatile private var acceptJob: Job? = null

    val isRunning: Boolean get() = running.get()
    val boundPort: Int get() = serverSocket?.localPort ?: -1

    fun start(bindHost: String, port: Int) {
        synchronized(this) {
            if (running.get()) stop()
            val addr = InetAddress.getByName(bindHost)
            val socket = ServerSocket(port, 64, addr).apply {
                reuseAddress = true
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            serverSocket = socket
            serverScope = scope
            running.set(true)
            acceptJob = scope.launch {
                while (isActive && running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: SocketException) {
                        break
                    } catch (_: Exception) {
                        if (!running.get()) break else continue
                    }
                    scope.launch {
                        handleClient(client)
                    }
                }
            }
        }
    }

    fun stop() {
        synchronized(this) {
            running.set(false)
            mcpEngine.cancelAllActive()
            runCatching { serverSocket?.close() }
            serverSocket = null
            acceptJob?.cancel()
            acceptJob = null
            serverScope?.cancel()
            serverScope = null
        }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 30_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())
            val req = readHttpRequest(input) ?: return

            if (req.method == "OPTIONS") {
                writeResponse(output, 204, "No Content", "text/plain", ByteArray(0))
                return
            }

            // Optional Bearer Token auth: open by default when blank.
            val requiredToken = bearerTokenProvider().trim()
            if (requiredToken.isNotEmpty()) {
                val authHeader = req.headers["authorization"]?.trim().orEmpty()
                val expected = "Bearer $requiredToken"
                if (authHeader != expected) {
                    writeJson(output, 401, "Unauthorized", buildJsonObject { put("error", "Unauthorized") })
                    return
                }
            }

            val path = req.path.substringBefore('?')
            try {
                routeRequest(req.method, path, req.body, sock, output)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IllegalArgumentException) {
                writeJson(output, 400, "Bad Request", buildJsonObject { put("error", error.message ?: "Bad request") })
            } catch (error: Exception) {
                writeJson(
                    output,
                    500,
                    "Internal Server Error",
                    buildJsonObject { put("error", error.message ?: error.javaClass.simpleName) },
                )
            }
        }
    }

    private suspend fun routeRequest(
        method: String,
        path: String,
        body: String,
        socket: Socket,
        output: OutputStream,
    ) {
        when {
            method == "GET" && path == "/v1/status" -> {
                val st = backend.status()
                val json = buildJsonObject {
                    put("ok", st.ok)
                    st.activeProviderId?.let { put("activeProviderId", it) }
                    st.activeModelId?.let { put("activeModelId", it) }
                    put("toolCount", st.toolCount)
                    put("tools", buildJsonArray { st.toolNames.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    put("recoverySuspended", st.recoverySuspended)
                }
                writeJson(output, 200, "OK", json)
            }

            method == "GET" && path == "/v1/sessions" -> {
                val sessions = backend.listSessions()
                val json = buildJsonObject {
                    put("sessions", buildJsonArray {
                        sessions.forEach { s ->
                            add(buildJsonObject {
                                put("sessionId", s.sessionId)
                                put("title", s.title)
                            })
                        }
                    })
                }
                writeJson(output, 200, "OK", json)
            }

            method == "POST" && path == "/v1/sessions" -> {
                val reqObj = parseJsonObjectOrEmpty(body)
                val title = reqObj["title"]?.jsonPrimitive?.contentOrNull
                val created = backend.createSession(title)
                writeJson(
                    output,
                    201,
                    "Created",
                    buildJsonObject {
                        put("sessionId", created.sessionId)
                        put("title", created.title)
                    },
                )
            }

            method == "POST" && path.startsWith("/v1/sessions/") && path.endsWith("/messages") -> {
                val sessionId = extractSessionId(path, "/messages")
                val reqObj = parseJsonObjectOrEmpty(body)
                val text = reqObj["text"]?.jsonPrimitive?.contentOrNull
                    ?: reqObj["prompt"]?.jsonPrimitive?.contentOrNull
                    ?: throw IllegalArgumentException("Missing 'text' or 'prompt'")
                val accepted = backend.sendMessage(
                    sessionId,
                    RemoteMessageRequest(
                        text = text,
                        systemPrompt = reqObj["systemPrompt"]?.jsonPrimitive?.contentOrNull,
                        providerId = reqObj["providerId"]?.jsonPrimitive?.contentOrNull,
                        modelId = reqObj["modelId"]?.jsonPrimitive?.contentOrNull,
                    ),
                )
                writeJson(
                    output,
                    202,
                    "Accepted",
                    buildJsonObject {
                        put("sessionId", accepted.sessionId)
                        put("runId", accepted.runId)
                        put("status", accepted.status)
                    },
                )
            }

            method == "GET" && path.startsWith("/v1/sessions/") && path.endsWith("/events") -> {
                val sessionId = extractSessionId(path, "/events")
                streamSseEvents(sessionId, socket, output)
            }

            method == "POST" && path.startsWith("/v1/sessions/") && path.endsWith("/stop") -> {
                val sessionId = extractSessionId(path, "/stop")
                val stopped = backend.stopSession(sessionId)
                writeJson(
                    output,
                    200,
                    "OK",
                    buildJsonObject {
                        put("sessionId", sessionId)
                        put("stopped", stopped)
                    },
                )
            }

            method == "POST" && path == "/v1/tools/call" -> {
                val reqObj = parseJsonObjectOrEmpty(body)
                val toolName = reqObj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: reqObj["tool"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'name' or 'tool'")
                val args = (reqObj["arguments"] as? JsonObject)
                    ?: (reqObj["args"] as? JsonObject)
                    ?: JsonObject(emptyMap())
                val res = backend.callTool(toolName, args)
                writeJson(
                    output,
                    200,
                    "OK",
                    buildJsonObject {
                        put("text", res.text)
                        put("isError", res.isError)
                        res.structuredContent?.let { put("structured", it) }
                    },
                )
            }

            path == "/mcp" && method == "POST" -> {
                val reply = mcpEngine.handleMessage(body)
                if (reply == null) {
                    writeResponse(output, 202, "Accepted", "application/json", ByteArray(0))
                } else {
                    writeResponse(output, 200, "OK", "application/json; charset=utf-8", reply.toByteArray(Charsets.UTF_8))
                }
            }

            path == "/mcp" && method == "GET" -> {
                writeJson(
                    output,
                    200,
                    "OK",
                    buildJsonObject {
                        put("server", "theta-host")
                        put("protocolVersion", McpServerEngine.LATEST_PROTOCOL_VERSION)
                        put("transport", "streamable-http")
                    },
                )
            }

            else -> {
                writeJson(output, 404, "Not Found", buildJsonObject { put("error", "Not found: $method $path") })
            }
        }
    }

    private suspend fun streamSseEvents(sessionId: String, socket: Socket, output: OutputStream) {
        socket.soTimeout = 0
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/event-stream; charset=utf-8\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Connection: close\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.UTF_8))
        output.flush()

        backend.subscribeSessionEvents(sessionId)
            .transformWhile { event ->
                emit(event)
                event.eventType != "done" && event.eventType != "error"
            }
            .collect { event ->
                val frame = "event: ${event.eventType}\ndata: ${event.data}\n\n"
                output.write(frame.toByteArray(Charsets.UTF_8))
                output.flush()
            }
    }

    private fun extractSessionId(path: String, suffix: String): String {
        val mid = path.removePrefix("/v1/sessions/").removeSuffix(suffix).trim('/')
        require(mid.isNotEmpty() && '/' !in mid) { "Invalid sessionId in path: $path" }
        return mid
    }

    private fun parseJsonObjectOrEmpty(body: String): JsonObject {
        if (body.isBlank()) return JsonObject(emptyMap())
        return Json.parseToJsonElement(body).jsonObject
    }

    private fun writeJson(output: OutputStream, status: Int, reason: String, body: JsonObject) {
        writeResponse(output, status, reason, "application/json; charset=utf-8", body.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeResponse(output: OutputStream, status: Int, reason: String, contentType: String, body: ByteArray) {
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Headers: Content-Type, Authorization\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private data class ParsedHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private fun readHttpRequest(input: InputStream): ParsedHttpRequest? {
        val requestLine = readAsciiLine(input) ?: return null
        val parts = requestLine.trim().split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val path = parts[1]
        val headers = linkedMapOf<String, String>()
        while (true) {
            val line = readAsciiLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
        val bodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
        return ParsedHttpRequest(method, path, headers, String(bodyBytes, Charsets.UTF_8))
    }

    private fun readAsciiLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) {
                return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val arr = buf.toByteArray()
                val len = if (arr.isNotEmpty() && prev == '\r'.code) arr.size - 1 else arr.size
                return String(arr, 0, len, Charsets.UTF_8)
            }
            if (buf.size() < 16_384) buf.write(b)
            prev = b
        }
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(out, offset, count - offset)
            if (n < 0) break
            offset += n
        }
        return if (offset == count) out else out.copyOf(offset)
    }

    companion object {
        private const val MAX_BODY_BYTES = 4 * 1024 * 1024
    }
}
