package io.github.bytejuno.thetacore.agent.provider.openai

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Dns
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.util.Base64
import java.util.concurrent.TimeUnit

class OpenAiImageClientTest {
    @Test fun publicAddressRangesDoNotRejectAdjacentPublicNetworks() {
        for (host in listOf("192.0.78.24", "198.51.1.1", "203.0.114.1", "8.8.8.8",
            "192.0.0.9", "192.0.0.10", "192.0.1.1", "192.0.3.1", "198.51.99.255", "198.51.101.0",
            "203.0.112.255", "203.0.114.0", "2001:4860:4860::8888", "2606:4700:4700::1111",
            "2001:1::1", "2001:3::1", "2001:4:112::1", "2001:20::1", "2001:30::1", "3fff:1000::1")) {
            assertTrue(host, publicImageAddress(InetAddress.getByName(host)))
            assertEquals(listOf(InetAddress.getByName(host)), PublicImageDns(Dns { listOf(InetAddress.getByName(host)) }).lookup("image.test"))
        }
        for (host in listOf("192.0.0.8", "192.0.2.1", "198.51.100.1", "203.0.113.1",
            "192.0.2.255", "198.51.100.255", "203.0.113.255", "2001:db8::1",
            "2001:2::1", "2001:1::4", "2001:10::1", "2002:7f00:1::1", "3fff::1", "3fff:fff::1"))
            assertFalse(host, publicImageAddress(InetAddress.getByName(host)))
    }
    private val bytes = byteArrayOf(1, 2, 3, 4)
    private fun snapshot(base: String) = OpenAiRunSnapshot(OpenAiProviderSettings("image", base, "image-model"), ApiKeyCredentials("synthetic-image-key"))
    private fun response(body: String, code: Int = 200) = MockResponse.Builder().code(code).body(body).build()
    @Test fun unauthenticatedGenerationOmitsAuthorizationHeader() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(response("""{"data":[{"b64_json":"${Base64.getEncoder().encodeToString(bytes)}"}]}"""))
            val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("anonymous", server.url("/v1").toString(), "image-model"), NoAuthCredentials)
            assertArrayEquals(bytes, OpenAiImageClient().generate(snapshot, "cat"))
            val request = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertNull(request.headers["Authorization"])
            assertEquals("/v1/images/generations", request.url.encodedPath)
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun base64RequestUsesConfiguredPathModelPromptAndKey() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(response("""{"data":[{"b64_json":"${Base64.getEncoder().encodeToString(bytes)}"}]}"""))
            val result = OpenAiImageClient().generate(snapshot(server.url("/custom/v1/").toString()), "画一只猫")
            assertArrayEquals(bytes, result)
            val request = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("POST", request.method)
            assertEquals("/custom/v1/images/generations", request.url.encodedPath)
            assertEquals("Bearer synthetic-image-key", request.headers["Authorization"])
            val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
            assertEquals("image-model", body.getValue("model").jsonPrimitive.content)
            assertEquals("画一只猫", body.getValue("prompt").jsonPrimitive.content)
            assertEquals(1, body.getValue("n").jsonPrimitive.int)
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun httpsDownloadUsesSeparateUnauthenticatedClientAndRejectsRedirect() = runBlocking {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        MockWebServer().use { source -> MockWebServer().use { images ->
            images.useHttps(serverTls.sslSocketFactory())
            source.start(); images.start()
            val download = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
                .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
            val client = OpenAiImageClient(OkHttpClient(), download)
            val url = images.url("/image?temporary=private-signature")
            source.enqueue(response(buildJsonObject { putJsonArray("data") { add(buildJsonObject { put("url", url.toString()) }) } }.toString()))
            images.enqueue(response("image-body"))
            assertEquals("image-body", client.generate(snapshot(source.url("/v1").toString()), "cat").toString(Charsets.UTF_8))
            val request = images.takeRequest(5, TimeUnit.SECONDS)!!
            assertNull(request.headers["Authorization"])
            assertNull(request.headers["Cookie"])
            source.enqueue(response("""{"data":[{"url":"$url"}]}"""))
            images.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1/private").build())
            try { client.generate(snapshot(source.url("/v1").toString()), "cat"); fail() }
            catch (error: ImageRequestException) { assertFalse(error.toString().contains("private-signature")) }
            assertEquals(2, images.requestCount)
            source.enqueue(response("""{"data":[{"url":"$url"}]}"""))
            images.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").body("busy").build())
            images.enqueue(response("must not be fetched"))
            try { client.generate(snapshot(source.url("/v1").toString()), "cat"); fail("Must not follow up the download") }
            catch (error: ImageRequestException) { assertFalse(error.toString().contains("private-signature")) }
            assertEquals(3, images.requestCount)
        } }
    }
    @Test fun publicDnsRejectsEveryLocalPrivateAndMixedAnswer() {
        for (host in listOf("127.0.0.1", "10.1.1.1", "169.254.169.254", "172.16.0.1", "192.168.1.1", "100.64.0.1", "198.18.0.1", "0.0.0.0", "::1", "fc00::1", "fe80::1", "2001:db8::1", "::ffff:127.0.0.1")) {
            assertFalse(host, publicImageAddress(InetAddress.getByName(host)))
        }
        val public = InetAddress.getByName("8.8.8.8")
        assertTrue(publicImageAddress(public))
        assertTrue(publicImageAddress(InetAddress.getByName("2001:4860:4860::8888")))
        val dns = PublicImageDns(Dns { listOf(public, InetAddress.getByName("127.0.0.1")) })
        try { dns.lookup("mixed.invalid"); fail() } catch (_: java.net.UnknownHostException) { }
        for (url in listOf("http://example.com/image", "https://secret@example.com/image", "file:///image", "https://example.com/a#b")) {
            try { imageDownloadUrl(url); fail(url) } catch (_: ImageRequestException) { }
        }
    }
    @Test fun errorsMalformedAndOversizedBodiesAreSanitizedWithoutRetry() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val responses = listOf(response("secret signed-url", 503), response("not json"),
                response("""{"data":[{"b64_json":"???"}]}"""),
                MockResponse.Builder().addHeader("Content-Length", ImageLimits.RESPONSE_BYTES + 1).build())
            for (reply in responses) {
                server.enqueue(reply)
                try { OpenAiImageClient().generate(snapshot(server.url("/v1").toString()), "cat"); fail() }
                catch (error: ImageRequestException) { assertNull(error.cause); assertFalse(error.toString().contains("secret")) }
            }
            assertEquals(responses.size, server.requestCount)
        }
    }
    @Test fun cancellingAnInFlightGenerationNeverRetries() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).body("{}").build())
            val task = async(Dispatchers.IO) { OpenAiImageClient().generate(snapshot(server.url("/v1").toString()), "cat") }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            withTimeout(5000) { task.cancelAndJoin() }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun dimensionsAreBoundedBeforeDecode() {
        assertTrue(ImageLimits.validDimensions(2048, 2048))
        assertFalse(ImageLimits.validDimensions(4096, 4096))
        assertFalse(ImageLimits.validDimensions(Int.MAX_VALUE, Int.MAX_VALUE))
        assertFalse(ImageLimits.validDimensions(0, 1))
    }

    @Test fun openAiOptionsMapSizeAndQualityForGptImageAndDallE() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val encoded = Base64.getEncoder().encodeToString(bytes)
            server.enqueue(response("""{"data":[{"b64_json":"$encoded"}]}"""))
            val gptSnapshot = OpenAiRunSnapshot(
                OpenAiProviderSettings("openai", server.url("/v1").toString(), "gpt-image-1"),
                ApiKeyCredentials("k"),
                customHeaders = mapOf("X-Custom" to "one"),
            )
            val result = OpenAiImageClient().generate(
                gptSnapshot,
                "sunset",
                ImageGenerationOptions(aspectRatio = "16:9", resolution = "2K"),
            )
            assertArrayEquals(bytes, result)
            val req = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("one", req.headers["X-Custom"])
            val body = Json.parseToJsonElement(req.body!!.utf8()).jsonObject
            assertEquals("1536x1024", body.getValue("size").jsonPrimitive.content)
            assertEquals("medium", body.getValue("quality").jsonPrimitive.content)

            server.enqueue(response("""{"data":[{"b64_json":"$encoded"}]}"""))
            val dalleSnapshot = OpenAiRunSnapshot(
                OpenAiProviderSettings("openai", server.url("/v1").toString(), "dall-e-3"),
                ApiKeyCredentials("k"),
            )
            OpenAiImageClient().generate(
                dalleSnapshot,
                "portrait",
                ImageGenerationOptions(aspectRatio = "9:16", resolution = "4K"),
            )
            val dalleBody = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
            assertEquals("1024x1536", dalleBody.getValue("size").jsonPrimitive.content)
            assertEquals("hd", dalleBody.getValue("quality").jsonPrimitive.content)
        }
    }

    @Test fun openAiReferenceImagesUseMultipartEditsEndpoint() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val encoded = Base64.getEncoder().encodeToString(bytes)
            server.enqueue(response("""{"data":[{"b64_json":"$encoded"}]}"""))
            val result = OpenAiImageClient().generate(
                snapshot(server.url("/v1").toString()),
                "add sunglasses",
                ImageGenerationOptions(aspectRatio = "1:1", resolution = "1K", referenceImages = listOf(byteArrayOf(9, 8, 7))),
            )
            assertArrayEquals(bytes, result)
            val req = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/v1/images/edits", req.url.encodedPath)
            assertTrue(req.headers["Content-Type"].orEmpty().startsWith("multipart/form-data"))
            val payload = req.body!!.utf8()
            assertTrue(payload.contains("name=\"image[]\""))
            assertTrue(payload.contains("add sunglasses"))
        }
    }

    @Test fun geminiNativeImageGenerationSendsInlineRefsAndImageConfig() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val outEncoded = Base64.getEncoder().encodeToString(bytes)
            server.enqueue(response("""{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"$outEncoded"}}]}}]}"""))
            val geminiSnapshot = OpenAiRunSnapshot(
                OpenAiProviderSettings("gemini", server.url("/v1beta").toString(), "gemini-2.5-flash-image"),
                ApiKeyCredentials("g-key"),
                protocol = "gemini",
                customHeaders = mapOf("X-Trace" to "img"),
            )
            val ref = byteArrayOf(4, 5, 6)
            val result = OpenAiImageClient().generate(
                geminiSnapshot,
                "make it watercolor",
                ImageGenerationOptions(aspectRatio = "4:3", resolution = "2K", referenceImages = listOf(ref)),
            )
            assertArrayEquals(bytes, result)
            val req = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/v1beta/models/gemini-2.5-flash-image:generateContent", req.url.encodedPath)
            assertEquals("g-key", req.headers["x-goog-api-key"])
            assertEquals("img", req.headers["X-Trace"])
            val body = Json.parseToJsonElement(req.body!!.utf8()).jsonObject
            val parts = body.getValue("contents").jsonArray.single().jsonObject.getValue("parts").jsonArray
            assertEquals("make it watercolor", parts[0].jsonObject.getValue("text").jsonPrimitive.content)
            assertEquals(Base64.getEncoder().encodeToString(ref), parts[1].jsonObject.getValue("inlineData").jsonObject.getValue("data").jsonPrimitive.content)
            val imageConfig = body.getValue("generationConfig").jsonObject.getValue("imageConfig").jsonObject
            assertEquals("4:3", imageConfig.getValue("aspectRatio").jsonPrimitive.content)
            assertEquals("2K", imageConfig.getValue("imageSize").jsonPrimitive.content)

            // Also accept snake_case inline_data and reject missing image payload cleanly.
            server.enqueue(response("""{"candidates":[{"content":{"parts":[{"inline_data":{"mime_type":"image/png","data":"$outEncoded"}}]}}]}"""))
            assertArrayEquals(bytes, OpenAiImageClient().generate(geminiSnapshot, "snake"))

            server.enqueue(response("""{"candidates":[{"content":{"parts":[{"text":"no image"}]}}]}"""))
            try {
                OpenAiImageClient().generate(geminiSnapshot, "missing")
                fail("Expected INVALID_RESPONSE")
            } catch (error: ImageRequestException) {
                assertEquals(ImageRequestException.Failure.INVALID_RESPONSE, error.failure)
            }
        }
    }
}

