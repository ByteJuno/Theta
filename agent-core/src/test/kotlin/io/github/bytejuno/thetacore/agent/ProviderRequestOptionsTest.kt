package io.github.bytejuno.thetacore.agent

import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.transport.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.*

class ProviderRequestOptionsTest {
    @Test fun `headers normalize and reject reserved names controls and invalid bounds`() {
        assertEquals(mapOf("X-Tenant" to "team"), validateCustomHeaders(mapOf(" X-Tenant " to " team ")))
        listOf("Authorization", "x-api-key", "X-Goog-Api-Key", "Host", "anthropic-version",
            "Content-Length", "Content-Type", "Transfer-Encoding", "Connection", "Accept-Encoding", "Accept").forEach { name ->
            assertFailsWith<IllegalArgumentException> { validateCustomHeaders(mapOf(name to "override")) }
            assertFailsWith<IllegalArgumentException> { OkHttpModelTransport(customHeaders = mapOf(name to "override")) }
        }
        listOf("", " ", "bad name", "bad:name", "x\r\n", "x\t", "é", "a".repeat(129)).forEach { name ->
            assertFailsWith<IllegalArgumentException> { validateCustomHeaders(mapOf(name to "value")) }
        }
        listOf("", " ", "a\r\nb", "\nvalue", "v\u0000", "v\u007f", "v".repeat(4097)).forEach { value ->
            assertFailsWith<IllegalArgumentException> { validateCustomHeaders(mapOf("X-Test" to value)) }
        }
        assertEquals(32, validateCustomHeaders((1..32).associate { "X-$it" to "v" }).size)
        assertFailsWith<IllegalArgumentException> { validateCustomHeaders((1..33).associate { "X-$it" to "v" }) }
        assertFailsWith<IllegalArgumentException> { validateCustomHeaders(mapOf("X-Test" to "a", "x-test" to "b")) }
        assertEquals(4096, validateCustomHeaders(mapOf("a".repeat(128) to "v".repeat(4096))).values.single().length)
    }

    @Test fun `anthropic version accepts tokens only`() {
        assertNull(validateAnthropicVersion(null)); assertNull(validateAnthropicVersion("  "))
        assertEquals("2023-06-01", validateAnthropicVersion(" 2023-06-01 "))
        listOf("bad value", "a/b", "a\r\nb", "a".repeat(65), "版本").forEach {
            assertFailsWith<IllegalArgumentException> { validateAnthropicVersion(it) }
        }
    }

    @Test fun `transport preserves custom headers and version across authentication changes`(): Unit = runBlocking {
        val draft = mutableMapOf(" X-Tenant " to " team ")
        val original = OkHttpModelTransport(customHeaders = draft, anthropicVersion = " 2024-01-01 ")
        draft[" X-Tenant "] = "changed"
        val transport = original.withAuthentication(ModelAuthentication.GEMINI).withAuthentication(ModelAuthentication.ANTHROPIC)
        assertSame(transport, transport.withAuthentication(ModelAuthentication.ANTHROPIC))
        ServerSocket(0).use { server ->
            val captured = CompletableDeferred<Map<String, String>>()
            val worker = thread(isDaemon = true) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        input.readLine()
                        val headers = linkedMapOf<String, String>()
                        while (true) {
                            val line = input.readLine() ?: error("Unexpected EOF")
                            if (line.isEmpty()) break
                            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                        }
                        repeat(headers.getValue("content-length").toInt()) { check(input.read() != -1) }
                        captured.complete(headers)
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            flush()
                        }
                    }
                } catch (error: Throwable) { captured.completeExceptionally(error) }
            }
            try {
                withTimeout(5_000) { transport.exchange("http://127.0.0.1:${server.localPort}/", "{}", "test-key").toList() }
                val headers = withTimeout(5_000) { captured.await() }
                assertEquals("team", headers["x-tenant"])
                assertEquals("2024-01-01", headers["anthropic-version"])
                assertEquals("test-key", headers["x-api-key"])
                assertNull(headers["authorization"]); assertNull(headers["x-goog-api-key"])
            } finally { server.close(); worker.join(5_000) }
        }
    }

    @Test fun `responses compatibility and extra body survive snapshot copies and reasoning adjustment`() {
        val extra = Json.parseToJsonElement("""{"seed":42}""").jsonObject
        val settings = OpenAiProviderSettings("test", "https://example.invalid/v1", "model",
            parameters = OpenAiParameters(reasoningLevel = "high"),
            compat = OpenAiChatConfig.Compat(schemaProfile = SchemaProfile.BASIC, supportsImageInput = false),
            reasoningLevels = listOf("low"), extraBody = extra)
        val snapshot = OpenAiRunSnapshot(settings, NoAuthCredentials, "openai-responses",
            customHeaders = mapOf("X-Tenant" to "team"), anthropicVersion = "2024-01-01")
            .withImageSnapshot(null).withReasoningCapabilityRecorder {}
        assertEquals(SchemaProfile.BASIC, snapshot.responsesConfig().schemaProfile)
        assertFalse(snapshot.responsesConfig().supportsImageInput)
        assertEquals("low", snapshot.settings.parameters.reasoningLevel)
        assertEquals(extra, snapshot.request().extraBody)
        assertTrue(snapshot.request { extraBody = JsonObject(emptyMap()) }.extraBody.isEmpty())
        assertEquals(mapOf("X-Tenant" to "team"), snapshot.customHeaders)
        assertEquals("2024-01-01", snapshot.anthropicVersion)
    }
}
