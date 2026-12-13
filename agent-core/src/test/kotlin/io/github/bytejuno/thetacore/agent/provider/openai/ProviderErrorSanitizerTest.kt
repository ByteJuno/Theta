package io.github.bytejuno.thetacore.agent.provider.openai

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.transport.ModelTransport
import io.github.bytejuno.thetacore.agent.transport.TransportEvent
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.*

class ProviderErrorSanitizerTest {
    private val config = OpenAiChatConfig("provider", "https://example.invalid/v1")
    private fun req() = chatRequest("deepseek-reasoner") {
        messages = listOf(message(Role.USER, textPart("hello")))
    }

    @Test fun `parses diverse provider and gateway error payloads while preserving sanitized detail`() = runTest {
        val cases = listOf(
            Triple(402, """{"error":{"code":"insufficient_balance","message":"Account balance is too low"}}""", ModelErrorCode.QUOTA),
            Triple(404, """{"detail":"Model 'missing-v1' does not exist"}""", ModelErrorCode.MODEL_NOT_FOUND),
            Triple(400, """{"error":"The parameter 'temperature' is not supported for this model"}""", ModelErrorCode.UNSUPPORTED_PARAMETER),
            Triple(400, """{"detail":[{"msg":"maximum context length exceeded"}]}""", ModelErrorCode.CONTEXT_TOO_LONG),
            Triple(502, """<html><head><title>502 Bad Gateway</title></head><body>upstream failed</body></html>""", ModelErrorCode.SERVER),
            Triple(504, """{"message":"Upstream gateway timed out"}""", ModelErrorCode.TIMEOUT),
        )
        for ((status, body, expectedCode) in cases) {
            val transport = ModelTransport { _, _, _ ->
                flow {
                    emit(TransportEvent.Headers(status, "application/json", null))
                    emit(TransportEvent.Bytes(body.toByteArray()))
                }
            }
            val event = OpenAiChatProvider(config, transport).chat(req(), Credentials { "test-token-123" }).toList().last()
            val error = assertIs<ModelEvent.Failed>(event).error
            assertEquals(expectedCode, error.code, "HTTP $status body=$body")
            assertEquals(status, error.httpStatus)
            assertNotNull(error.detail, "Expected sanitized detail for HTTP $status")
            assertTrue(error.detail!!.isNotBlank())
        }
    }

    @Test fun `strictly scrubs active credentials tokens JWTs URLs and PEM blocks from error detail`() = runTest {
        val activeSecret = "custom-nonprefixed-secret-999"
        val leakedBody = """
            {"error":{"type":"authentication_error","message":"Rejected Authorization: Bearer $activeSecret, key sk-proj-abc123456789, jwt eyJhbGciOiJIUzI1NiJ9.payloadSecret.sigValue, url https://user:pass@proxy.example/v1?api_key=leak123"}}
        """.trimIndent()
        val transport = ModelTransport { _, _, _ ->
            flow {
                emit(TransportEvent.Headers(401, "application/json", null))
                emit(TransportEvent.Bytes(leakedBody.toByteArray()))
            }
        }
        val event = OpenAiChatProvider(config, transport).chat(req(), Credentials { activeSecret }).toList().last()
        val error = assertIs<ModelEvent.Failed>(event).error
        assertEquals(ModelErrorCode.AUTH, error.code)
        assertEquals(401, error.httpStatus)
        val combined = "${error.message}\n${error.detail.orEmpty()}\n${error.param.orEmpty()}"
        for (secret in listOf(activeSecret, "sk-proj-abc123456789", "payloadSecret", "user:pass", "leak123")) {
            assertFalse(combined.contains(secret), "Secret '$secret' leaked into: $combined")
        }
        assertTrue(error.detail!!.contains("authentication_error"))
    }

    @Test fun `classifies timeout DNS TLS refused and EOF transport exceptions accurately`() = runTest {
        val cases = listOf(
            SocketTimeoutException("Read timed out") to (ModelErrorCode.TIMEOUT to "timed out"),
            UnknownHostException("api.example.invalid") to (ModelErrorCode.NETWORK to "DNS"),
            SSLHandshakeException("cert failed") to (ModelErrorCode.NETWORK to "TLS"),
            ConnectException("Connection refused") to (ModelErrorCode.NETWORK to "refused"),
            EOFException("unexpected end of stream") to (ModelErrorCode.NETWORK to "EOF"),
        )
        for ((exception, expected) in cases) {
            val transport = ModelTransport { _, _, _ -> flow { throw exception } }
            val event = OpenAiChatProvider(config, transport).chat(req(), Credentials { "key" }).toList().last()
            val error = assertIs<ModelEvent.Failed>(event).error
            assertEquals(expected.first, error.code)
            assertTrue(error.detail.orEmpty().contains(expected.second, ignoreCase = true),
                "Expected '${expected.second}' in '${error.detail}'")
        }
    }

    @Test fun `extracts Gemini array error payload`() {
        val body = """[{"error":{"code":400,"message":"API key not valid","status":"INVALID_ARGUMENT"}}]"""
        val obj = assertNotNull(extractProviderErrorObject(body))
        assertEquals("API key not valid", obj.string("message"))
        assertEquals("INVALID_ARGUMENT", obj.string("status"))
    }
}
