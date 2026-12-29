package io.github.bytejuno.thetacore.agent.provider.gemini

import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.transport.*
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.*

class VertexEndpointTest {
    private val express = VertexEndpoint()
    private val regional = VertexEndpoint("test-demo", "us-central1")

    @Test fun nativeRoutesAndAuthenticationStayInSync() {
        val routes = mapOf(
            express to "aiplatform.googleapis.com/v1",
            VertexEndpoint("1234567890") to "aiplatform.googleapis.com/v1/projects/1234567890/locations/global",
            regional to "us-central1-aiplatform.googleapis.com/v1/projects/test-demo/locations/us-central1",
            VertexEndpoint("test-demo", "eu") to "aiplatform.eu.rep.googleapis.com/v1/projects/test-demo/locations/eu",
            VertexEndpoint("test-demo", "us") to "aiplatform.us.rep.googleapis.com/v1/projects/test-demo/locations/us",
        )
        routes.forEach { (address, path) ->
            val base = "https://$path/publishers/google"
            assertEquals(address, VertexEndpoint.parse("$base/"))
            val config = GeminiConfig("vertex", base)
            assertEquals("$base/models/test:streamGenerateContent?alt=sse", config.endpoint("models/test").toString())
            val auth = VertexEndpoint.authentication(config.base.toString())
            val request = Request.Builder().url(config.endpoint("test")).modelAuthentication("sample", auth).build()
            assertEquals(if (address.express) "sample" else null, request.header("x-goog-api-key"))
            assertEquals(if (address.express) null else "Bearer sample", request.header("Authorization"))
        }
        val native = "https://generativelanguage.googleapis.com/v1beta"
        assertNull(VertexEndpoint.parse(native))
        assertEquals(ModelAuthentication.GEMINI, VertexEndpoint.authentication(native))
    }

    @Test fun invalidScopesAndNonCanonicalUrlsNeverOptIn() {
        val base = regional.baseUrl
        listOf("$base?key=test", "$base#test", base.replace("https:", "http:"), base.replace("://", "://test@"),
            base.replace("googleapis.com", "googleapis.com.invalid"), base.replace("com/", "com:9999/"),
            base.replace("locations/us-central1", "locations/global"), base.replace("/v1/", "/v1beta1/"),
            base.replace("/google", "/other"), base.replace("test-demo", "test%2Fdemo"), "$base/models",
        ).forEach { assertNull(VertexEndpoint.parse(it), it) }
        listOf("abc", "Project", "test/demo", "sample-", "../project", "test.demo").forEach {
            assertFailsWith<IllegalArgumentException> { VertexEndpoint(it) }
        }
        assertFailsWith<IllegalArgumentException> { VertexEndpoint("", "us") }
        assertFailsWith<IllegalArgumentException> { VertexEndpoint("test-demo", "us-east1.example") }
    }

    @Test fun discoveryStopsBeforeReadingCredentials() = runTest {
        for (endpoint in listOf(express, regional)) {
            val failure = assertFailsWith<ModelsRequestException> {
                GeminiModelsClient().fetch(endpoint.baseUrl, Credentials { fail("unexpected credential read") })
            }
            assertEquals(ModelsRequestException.Failure.INVALID_SETTINGS, failure.failure)
        }
    }

    @Test fun imageRequestUsesTheSameScopeAsChat() = kotlinx.coroutines.runBlocking {
        for (endpoint in listOf(express, regional)) {
            val recorded = java.util.concurrent.atomic.AtomicReference<Request>()
            val http = OkHttpClient.Builder().addInterceptor {
                recorded.set(it.request())
                Response.Builder().code(200).message("OK").request(it.request()).protocol(Protocol.HTTP_1_1)
                    .body("""{"candidates":[{"content":{"parts":[{"inlineData":{"data":"AQID"}}]}}]}""".toResponseBody()).build()
            }.build()
            val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("vertex", endpoint.baseUrl, "image"),
                ApiKeyCredentials("test-only"), "gemini")
            assertContentEquals(byteArrayOf(1, 2, 3), OpenAiImageClient(http, http).generate(snapshot, "flower"))
            val request = recorded.get()
            assertEquals(endpoint.baseUrl + "/models/image:generateContent", request.url.toString())
            assertEquals(if (endpoint.express) "test-only" else null, request.header("x-goog-api-key"))
            assertEquals(if (endpoint.express) null else "Bearer test-only", request.header("Authorization"))
        }
    }
}
