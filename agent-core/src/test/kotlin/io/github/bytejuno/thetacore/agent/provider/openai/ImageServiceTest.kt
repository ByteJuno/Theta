package io.github.bytejuno.thetacore.agent.provider.openai

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ImageServiceTest {
    private val qwen = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    private val xai = "https://api.x.ai/v1"
    private val ark = "https://ark.cn-beijing.volces.com/api/v3"
    private val silicon = "https://api.siliconflow.cn/v1"
    private val refs = listOf(byteArrayOf(1), byteArrayOf(2))
    private fun caps(url: String, model: String) = imageCapabilities(url, "openai-chat", model)

    @Test fun compatibilityProxiesKeepOpenAiRoutingAndPaths() {
        for (url in listOf("https://api.x.ai.other.test/v1", "https://example.org/ark.cn-beijing.volces.com",
            "https://api.siliconflow.cn:8443/v1", "https://dashscope.aliyuncs.com/private/v1")) {
            val cap = caps(url, "qwen-image-2.0")
            assertEquals(ImageService.OPENAI, cap.service)
            assertEquals("$url/images/edits", cap.service.imageEndpoint(url.toHttpUrl(), true).toString())
        }
        assertEquals(ImageService.GEMINI, imageCapabilities(qwen, "gemini", "test").service)
    }

    @Test fun qwenUsesMultimodalMessagesAndTheConfiguredOriginWithoutChatPath() {
        val model = "qwen-image-2.0-pro"
        val cap = caps(qwen, model)
        assertEquals(3, cap.maxReferences)
        val url = cap.service.imageEndpoint(qwen.toHttpUrl(), true)
        assertEquals("dashscope.aliyuncs.com", url.host)
        assertEquals("/api/v1/services/aigc/multimodal-generation/generation", url.encodedPath)
        val body = cap.vendorImageBody(model, "edit", ImageGenerationOptions("9:16", "2K", refs))
        val content = body.getValue("input").jsonObject.getValue("messages").jsonArray.single()
            .jsonObject.getValue("content").jsonArray
        assertEquals("data:image/png;base64,AQ==", content.first().jsonObject["image"]!!.jsonPrimitive.content)
        assertEquals("edit", content.last().jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("1536*2688", body["parameters"]!!.jsonObject["size"]!!.jsonPrimitive.content)
        val auto = cap.vendorImageBody(model, "edit", ImageGenerationOptions(referenceImages = refs))
        assertNull(auto["parameters"]!!.jsonObject["size"])
        val json = """{"output":{"choices":[{"message":{"content":[{"text":"ok"},{"image":"https://cdn.example/out"}]}}]}}"""
        assertEquals("https://cdn.example/out", cap.service.imageItem(Json.parseToJsonElement(json).jsonObject)["url"]!!.jsonPrimitive.content)
    }

    @Test fun xaiEditsUseObjectsForOneAndArraysForSeveral() {
        val model = "grok-imagine-image-2.0"
        val cap = caps(xai, model)
        assertEquals("/v1/images/edits", cap.service.imageEndpoint(xai.toHttpUrl(), true).encodedPath)
        val edit = cap.vendorImageBody(model, "p", ImageGenerationOptions("16:9", "2K", refs.take(1)))
        assertEquals("image_url", edit["image"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("2k", edit["resolution"]!!.jsonPrimitive.content)
        assertEquals("16:9", edit["aspect_ratio"]!!.jsonPrimitive.content)
        val many = cap.vendorImageBody(model, "p", ImageGenerationOptions(referenceImages = refs))
        assertEquals(2, many["images"]!!.jsonArray.size)
        assertNull(many["image"])
    }

    @Test fun seedreamUsesGenerationRouteForEditsAndRespectsMinimumTier() {
        val model = "doubao-seedream-4-5-251128"
        val cap = caps(ark, model)
        assertEquals(listOf("2K", "4K"), cap.resolutions)
        assertEquals("/api/v3/images/generations", cap.service.imageEndpoint(ark.toHttpUrl(), true).encodedPath)
        val body = cap.vendorImageBody(model, "p", ImageGenerationOptions("3:4", referenceImages = refs))
        assertEquals("1776x2368", body["size"]!!.jsonPrimitive.content)
        assertEquals(2, body.getValue("image").jsonArray.size)
        assertFalse(cap.accepts(ImageGenerationOptions(resolution = "1K")))
        assertEquals(0, caps(ark, "doubao-seedream-3-0-t2i").maxReferences)
    }

    @Test fun siliconFlowValidatesEditAndMapsResponse() {
        val kolors = caps(silicon, "Kwai-Kolors/Kolors")
        assertFalse(kolors.accepts(ImageGenerationOptions("16:9")))
        assertFalse(kolors.accepts(ImageGenerationOptions(referenceImages = refs.take(1))))
        val model = "Qwen/Qwen-Image-Edit"
        val cap = caps(silicon, model)
        assertFalse(cap.accepts(ImageGenerationOptions(referenceImages = refs)))
        val body = cap.vendorImageBody(model, "p", ImageGenerationOptions("16:9", "2K", refs.take(1)))
        assertEquals("1664x928", body.getValue("image_size").jsonPrimitive.content)
        assertTrue(body.getValue("image").jsonPrimitive.content.startsWith("data:image/png;base64,"))
        val json = Json.parseToJsonElement("""{"images":[{"url":"https://images.example/out"}]}""").jsonObject
        assertEquals(json["images"]!!.jsonArray.single(), cap.service.imageItem(json))
    }

    @Test fun actualClientUsesOneShotJsonAndIsolatesDownloadFromGenerationHeaders() = runBlocking<Unit> {
        val model = "qwen-image-2.0"
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("qwen", qwen, model),
            ApiKeyCredentials("test-key"), customHeaders = mapOf("X-Client" to "tester"))
        var calls = 0
        fun fake(respond: (Request) -> String) = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls++
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                .body(respond(request).toResponseBody()).build()
        }.build()
        val provider = fake {
            assertTrue(it.body!!.isOneShot())
            assertEquals("Bearer test-key", it.header("Authorization"))
            assertEquals("tester", it.header("X-Client"))
            assertTrue(Buffer().also { buf -> it.body!!.writeTo(buf) }.readUtf8().contains("scene"))
            """{"output":{"choices":[{"message":{"content":[{"image":"https://cdn.example/out"}]}}]}}"""
        }
        val download = fake {
            assertNull(it.header("Authorization"))
            assertNull(it.header("X-Client"))
            assertEquals("cdn.example", it.url.host)
            "pixels"
        }
        val client = OpenAiImageClient(provider, download)
        assertArrayEquals("pixels".toByteArray(), client.generate(snapshot, "scene"))
        assertEquals(2, calls)
    }
}
