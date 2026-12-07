package io.github.bytejuno.thetacore.agent.mcp

import kotlinx.coroutines.delay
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpServerEngineTest {

    @Test
    fun initializeListCallPingAndCancelRoundTrip() = runBlocking {
        val provider = object : McpServerToolProvider {
            override suspend fun listTools(): List<McpServerToolDescriptor> = listOf(
                McpServerToolDescriptor(
                    name = "host/clock",
                    description = "Read host clock",
                    inputSchema = buildJsonObject { put("type", "object") },
                ),
                McpServerToolDescriptor(
                    name = "host/slow",
                    description = "Slow cancellable tool",
                    inputSchema = buildJsonObject { put("type", "object") },
                ),
            )

            override suspend fun callTool(name: String, arguments: JsonObject): McpServerToolResult = when (name) {
                "host/clock" -> McpServerToolResult(
                    text = "2026-12-07T00:00:00Z",
                    isError = false,
                    structuredContent = buildJsonObject { put("epoch", 1796601600) },
                )
                "host/slow" -> {
                    delay(10_000)
                    McpServerToolResult("done")
                }
                else -> McpServerToolResult("Unknown tool: $name", isError = true)
            }
        }

        val engine = McpServerEngine(provider, serverName = "theta-host", serverVersion = "2.0.0")

        // 1. initialize (2025-11-25)
        val initRaw = engine.handleMessage("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"cursor","version":"1.0"}}}""")!!
        val initObj = Json.parseToJsonElement(initRaw).jsonObject
        assertEquals("2025-11-25", initObj["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
        assertEquals("theta-host", initObj["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        // 2. notifications/initialized returns null (202 Accepted)
        assertNull(engine.handleMessage("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))

        // 3. ping
        val pingRaw = engine.handleMessage("""{"jsonrpc":"2.0","id":2,"method":"ping"}""")!!
        assertTrue(Json.parseToJsonElement(pingRaw).jsonObject["result"] is JsonObject)

        // 4. tools/list
        val listRaw = engine.handleMessage("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}""")!!
        val tools = Json.parseToJsonElement(listRaw).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(2, tools.size)
        assertEquals("host/clock", tools[0].jsonObject["name"]!!.jsonPrimitive.content)

        // 5. tools/call
        val callRaw = engine.handleMessage("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"host/clock","arguments":{}}}""")!!
        val callResult = Json.parseToJsonElement(callRaw).jsonObject["result"]!!.jsonObject
        assertFalse(callResult["isError"]!!.jsonPrimitive.boolean)
        assertEquals("2026-12-07T00:00:00Z", callResult["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(1796601600, callResult["structuredContent"]!!.jsonObject["epoch"]!!.jsonPrimitive.int)

        // 6. notifications/cancelled cancels in-flight request
        var slowReply: String? = null
        val slowJob = launch {
            slowReply = engine.handleMessage("""{"jsonrpc":"2.0","id":"req-99","method":"tools/call","params":{"name":"host/slow","arguments":{}}}""")
        }
        delay(60)
        assertNull(engine.handleMessage("""{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":"req-99"}}"""))
        slowJob.join()
        val slowObj = Json.parseToJsonElement(slowReply!!).jsonObject
        assertEquals(-32800, slowObj["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)

        // 7. unknown method returns -32601
        val unknownRaw = engine.handleMessage("""{"jsonrpc":"2.0","id":5,"method":"nope/method"}""")!!
        assertEquals(-32601, Json.parseToJsonElement(unknownRaw).jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }
}
