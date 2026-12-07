package io.github.bytejuno.thetacore.agent.mcp

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Tool descriptor exposed by the built-in host MCP Server. */
data class McpServerToolDescriptor(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
)

/** Result of invoking a host tool through the built-in MCP Server. */
data class McpServerToolResult(
    val text: String,
    val isError: Boolean = false,
    val structuredContent: JsonElement? = null,
)

/** Host-provided tool catalog and execution bridge for [McpServerEngine]. */
interface McpServerToolProvider {
    suspend fun listTools(): List<McpServerToolDescriptor>
    suspend fun callTool(name: String, arguments: JsonObject): McpServerToolResult
}

/**
 * Built-in MCP JSON-RPC 2.0 Server engine compatible with MCP `2026-07-28` and `2025-11-25`.
 *
 * Handles:
 * - `initialize`
 * - `notifications/initialized`
 * - `ping`
 * - `tools/list`
 * - `tools/call`
 * - `notifications/cancelled`
 */
class McpServerEngine(
    private val toolProvider: McpServerToolProvider,
    private val serverName: String = "theta-host",
    private val serverVersion: String = "1.0.0",
) {
    private val activeRequests = ConcurrentHashMap<String, Job>()

    /**
     * Handles a single JSON-RPC 2.0 request or notification body.
     * Returns a JSON-RPC response string, or `null` for notifications (HTTP 202 Accepted).
     */
    suspend fun handleMessage(rawBody: String): String? {
        val parsed = try {
            Json.parseToJsonElement(rawBody).jsonObject
        } catch (_: Exception) {
            return errorResponse(JsonNull, -32700, "Parse error").toString()
        }

        val idElement = parsed["id"]
        val method = parsed["method"]?.jsonPrimitive?.contentOrNull
            ?: return errorResponse(idElement ?: JsonNull, -32600, "Invalid Request: missing method").toString()
        val params = parsed["params"] as? JsonObject ?: JsonObject(emptyMap())

        // Handle notifications (no id)
        if (idElement == null || idElement is JsonNull) {
            when (method) {
                "notifications/initialized" -> return null
                "notifications/cancelled" -> {
                    val targetId = params["requestId"]?.let(::normalizeIdKey)
                    if (targetId != null) {
                        activeRequests.remove(targetId)?.cancel(CancellationException("Cancelled by MCP client"))
                    }
                    return null
                }
                else -> return null
            }
        }

        val idKey = normalizeIdKey(idElement)
        val job = currentCoroutineContext()[Job]
        if (job != null) activeRequests[idKey] = job

        return try {
            val result: JsonObject = when (method) {
                "initialize" -> handleInitialize(params)
                "ping" -> JsonObject(emptyMap())
                "tools/list" -> handleToolsList()
                "tools/call" -> handleToolsCall(params)
                else -> return errorResponse(idElement, -32601, "Method not found: $method").toString()
            }
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", idElement)
                put("result", result)
            }.toString()
        } catch (cancelled: CancellationException) {
            errorResponse(idElement, -32800, "Request cancelled").toString()
        } catch (illegal: IllegalArgumentException) {
            errorResponse(idElement, -32602, illegal.message ?: "Invalid params").toString()
        } catch (error: Exception) {
            errorResponse(idElement, -32603, error.message ?: error.javaClass.simpleName).toString()
        } finally {
            activeRequests.remove(idKey)
        }
    }

    fun cancelAllActive() {
        activeRequests.keys.toList().forEach { key ->
            activeRequests.remove(key)?.cancel(CancellationException("MCP server stopped"))
        }
    }

    private fun handleInitialize(params: JsonObject): JsonObject {
        val requestedVersion = params["protocolVersion"]?.jsonPrimitive?.contentOrNull?.trim()
        val negotiated = if (requestedVersion in SUPPORTED_PROTOCOL_VERSIONS) {
            requestedVersion!!
        } else {
            LATEST_PROTOCOL_VERSION
        }
        return buildJsonObject {
            put("protocolVersion", negotiated)
            putJsonObject("capabilities") {
                putJsonObject("tools") {
                    put("listChanged", true)
                }
            }
            putJsonObject("serverInfo") {
                put("name", serverName)
                put("version", serverVersion)
            }
        }
    }

    private suspend fun handleToolsList(): JsonObject {
        val tools = toolProvider.listTools()
        return buildJsonObject {
            put("tools", buildJsonArray {
                tools.forEach { t ->
                    add(buildJsonObject {
                        put("name", t.name)
                        put("description", t.description)
                        put("inputSchema", t.inputSchema)
                    })
                }
            })
        }
    }

    private suspend fun handleToolsCall(params: JsonObject): JsonObject {
        val name = params["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("tools/call requires non-empty 'name'")
        val args = (params["arguments"] as? JsonObject) ?: JsonObject(emptyMap())
        val res = toolProvider.callTool(name, args)
        return buildJsonObject {
            putJsonArray("content") {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", res.text)
                })
            }
            put("isError", res.isError)
            res.structuredContent?.let { put("structuredContent", it) }
        }
    }

    private fun errorResponse(id: JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }

    private fun normalizeIdKey(elem: JsonElement): String =
        (elem as? JsonPrimitive)?.contentOrNull ?: elem.toString()

    companion object {
        const val LATEST_PROTOCOL_VERSION = "2026-07-28"
        val SUPPORTED_PROTOCOL_VERSIONS = setOf("2026-07-28", "2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
    }
}
