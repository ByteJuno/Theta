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

    @Test fun qwenFamiliesDistinguishGenerationAndRequiredEditsWithinTheHostBudget() {
        val cases = mapOf(
            "qwen-image" to 0..0, "qwen-image-plus" to 0..0,
            "qwen-image-edit" to 1..1, "qwen-image-edit-plus" to 1..3,
            "qwen-image-edit-plus-2025-12-15" to 1..3,
            "qwen-image-2.0" to 0..3, "qwen-image-3.0-pro" to 0..3, "qwen-image-3.0" to 0..3,
            "qwen-image-2.1-pro" to 0..4, "qwen-image-2.1-turbo" to 0..4, "Qwen-Image-3.5" to 0..4,
            "qwen-image-3.50" to 0..0,
        )
        for ((model, range) in cases) {
            val cap = caps(qwen, model)
            assertEquals(model, ImageService.QWEN, cap.service)
            assertEquals(model, range.first == 1, cap.requiresReference)
            assertEquals(model, range.last, cap.maxReferences)
            assertFalse(cap.acceptsReferenceCount(-1))
            assertFalse(cap.acceptsReferenceCount(ImageLimits.PER_MESSAGE + 1))
            for (count in 0..ImageLimits.PER_MESSAGE) {
                val options = ImageGenerationOptions(referenceImages = List(count) { byteArrayOf(1) })
                assertEquals("$model / $count", count in range, cap.accepts(options))
                if (count !in range) assertThrows(IllegalArgumentException::class.java) {
                    cap.vendorImageBody(model, "edit", options)
                }
            }
        }
    }

    @Test fun workspaceEndpointsPreserveTheExactOriginAndOnlyMatchStandardRoutes() {
        val edit = "qwen-image-edit-plus"
        val path = "/api/v1/services/aigc/multimodal-generation/generation"
        for (region in listOf("cn-beijing", "ap-southeast-1", "us-east-1", "eu-central-1", "ap-northeast-1", "cn-hongkong")) {
            val origin = "https://abc-123.$region.maas.aliyuncs.com"
            for (suffix in listOf("", "/compatible-mode/v1/", "/api/v1", path)) {
                val base = origin + suffix
                val cap = caps(base, edit)
                assertTrue(base, cap.requiresReference)
                assertEquals(origin + path, cap.service.imageEndpoint(base.toHttpUrl(), true).toString())
            }
        }
        val host = "abc.cn-beijing.maas.aliyuncs.com"
        for (base in listOf("http://$host", "https://$host:4430", "https://$host/v1/custom", "https://$host.other.test",
            "https://nested.$host", "https://abc.some-region.maas.aliyuncs.com", "https://cn-beijing.maas.aliyuncs.com")) {
            assertEquals(base, ImageService.OPENAI, caps(base, edit).service)
            assertFalse(caps(base, edit).requiresReference)
        }
        assertEquals(ImageService.OPENAI, caps("https://$host", "image-model").service)
        assertEquals(ImageService.OPENAI, imageCapabilities("https://$host", "plugin", edit).service)
        assertEquals(ImageService.GEMINI, imageCapabilities("https://$host", "gemini", edit).service)
    }

    @Test fun autoTwoKUsesLastNormalizedReferenceWithoutOverridingExplicitRatios() {
        val model = "qwen-image-3.5"
        val cap = caps(qwen, model)
        fun header(w: Int, h: Int) = java.nio.ByteBuffer.allocate(33)
            .putLong(0x89504E470D0A1A0AUL.toLong()).putInt(13).putInt(0x49484452).putInt(w).putInt(h).array()
        fun size(last: ByteArray, ratio: String? = null, tier: String = "2K"): String? {
            val opts = ImageGenerationOptions(ratio, tier, listOf(header(400, 400), last))
            return cap.vendorImageBody(model, "edit", opts).getValue("parameters").jsonObject["size"]?.jsonPrimitive?.content
        }
        for ((width, height) in listOf(900 to 1600, 1600 to 900, 400 to 400, 4096 to 1, 1 to 4096)) {
            val (w, h) = size(header(width, height))!!.split('*').map(String::toInt)
            assertTrue(w % 16 == 0 && h % 16 == 0 && maxOf(w, h) <= 3072)
            assertTrue(w * h in 512 * 512..2048 * 2048)
            assertEquals((width.toDouble() / height).coerceIn(0.35, 2.85), w.toDouble() / h, 0.03)
        }
        val ref = header(640, 480)
        assertEquals("1664*2496", size(ref, "2:3"))
        assertEquals("1152*768", size(ref, "3:2", "1K"))
        assertEquals("1536*2688", size(ref, "9:16"))
        assertNull(size(ref, tier = "1K"))
        assertNull(size(header(0, 40)))
        assertNull(size(header(Int.MAX_VALUE, 40)))
        assertNull(size(ref.copyOf(21)))
        assertNull(size(ref.also { it[12] = 0 }))
        assertFalse(caps(qwen, "qwen-image-edit").accepts(ImageGenerationOptions("2:3", referenceImages = refs.take(1))))
        assertFalse(caps("https://proxy.invalid/v1", model).accepts(ImageGenerationOptions("2:3")))
    }

    @Test fun editWithoutAnImageNeverReachesEitherClient() = runBlocking<Unit> {
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("qwen", qwen, "qwen-image-edit"), ApiKeyCredentials("test-key"))
        var calls = 0
        val blocked = OkHttpClient.Builder().addInterceptor {
            calls++
            throw AssertionError("No request expected")
        }.build()
        try {
            OpenAiImageClient(blocked, blocked).generate(snapshot, "draw")
            fail("Missing reference")
        } catch (_: ImageRequestException) {
            assertEquals(0, calls)
        }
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

    @Test fun siliconFlowChinaUsesTheImagesArrayWithoutUnsupportedEditSizes() {
        for ((model, count) in listOf("Qwen/Qwen-Image-Edit-2509" to 3, "Qwen/Qwen-Image-Edit" to 1)) {
            val cap = caps(silicon, model)
            assertEquals(count, cap.maxReferences)
            assertTrue(cap.requiresReference)
            assertTrue(cap.aspects.isEmpty() && cap.resolutions.isEmpty())
            assertFalse(cap.accepts(ImageGenerationOptions()))
            val inputs = List(count) { byteArrayOf(it.toByte()) }
            assertFalse(cap.accepts(ImageGenerationOptions("1:1", referenceImages = inputs)))
            assertFalse(cap.accepts(ImageGenerationOptions(resolution = "1K", referenceImages = inputs)))
            assertFalse(cap.accepts(ImageGenerationOptions(referenceImages = inputs + listOf(byteArrayOf(9)))))
            val body = cap.vendorImageBody(model, "edit", ImageGenerationOptions(referenceImages = inputs))
            assertEquals(setOf("model", "prompt", "images"), body.keys)
            val images = body.getValue("images").jsonArray
            assertEquals(count, images.size)
            images.forEachIndexed { index, entry ->
                assertEquals(setOf("url"), entry.jsonObject.keys)
                assertEquals("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(inputs[index]),
                    entry.jsonObject.getValue("url").jsonPrimitive.content)
            }
        }
    }

    @Test fun siliconFlowChinaOptionalReferencesRespectModelSizes() {
        val kolors = "Kwai-Kolors/Kolors"
        val cap = caps(silicon, kolors)
        assertFalse(cap.accepts(ImageGenerationOptions("16:9")))
        assertFalse(cap.accepts(ImageGenerationOptions(referenceImages = refs)))
        assertNull(cap.vendorImageBody(kolors, "draw", ImageGenerationOptions())["images"])
        val body = cap.vendorImageBody(kolors, "edit", ImageGenerationOptions("3:4", referenceImages = refs.take(1)))
        assertEquals(1, body.getValue("images").jsonArray.size)
        assertEquals("768x1024", body.getValue("image_size").jsonPrimitive.content)
        assertNull(body["image"])
        for ((id, expected) in listOf("sensenova/SenseNova-U1.6-8B-MoT" to "1664x2496",
            "OpenMOSS-Team/MOSS-Image" to "832x1216", "Qwen/Qwen-Image" to "768x1152")) {
            val model = caps(silicon, id)
            val request = model.vendorImageBody(id, "draw", ImageGenerationOptions("2:3"))
            assertEquals(expected, request.getValue("image_size").jsonPrimitive.content)
            val maxRefs = if (id.startsWith("sensenova")) 4 else 0
            assertEquals(maxRefs, model.maxReferences)
            if (maxRefs > 0) {
                val edit = model.vendorImageBody(id, "edit", ImageGenerationOptions("16:9", referenceImages = refs + refs))
                assertEquals(4, edit.getValue("images").jsonArray.size)
                assertEquals("2720x1536", edit.getValue("image_size").jsonPrimitive.content)
            }
        }
    }

    @Test fun siliconFlowInternationalValidatesEditAndMapsResponse() {
        val silicon = "https://api.siliconflow.com/v1"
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
