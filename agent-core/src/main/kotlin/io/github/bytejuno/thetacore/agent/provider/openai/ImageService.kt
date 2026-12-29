package io.github.bytejuno.thetacore.agent.provider.openai

import java.util.Base64
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class ImageService { OPENAI, GEMINI, XAI, DOUBAO, QWEN, SILICONFLOW }

data class ImageCapabilities(
    val service: ImageService,
    val maxReferences: Int = ImageLimits.PER_MESSAGE,
    val resolutions: List<String> = listOf("1K", "2K", "4K"),
    val aspects: List<String> = ImageGenerationOptions.SUPPORTED_ASPECT_RATIOS.toList(),
) {
    fun accepts(options: ImageGenerationOptions) =
        options.referenceImages.size <= maxReferences &&
            (options.resolution == null || options.resolution in resolutions) &&
            (options.aspectRatio == null || options.aspectRatio in aspects)
}

/** Resolve by the configured origin, never by model name alone. A compatibility proxy serving
 * similarly named models must continue to receive OpenAI requests at its configured base path. */
fun imageCapabilities(baseUrl: String, protocol: String, model: String): ImageCapabilities {
    val id = model.lowercase()
    val tiers = listOf("1K", "2K")
    if (protocol == "gemini") return when {
        baseUrl.toHttpUrlOrNull()?.host != "generativelanguage.googleapis.com" -> ImageCapabilities(ImageService.GEMINI)
        "flash-lite" in id -> ImageCapabilities(ImageService.GEMINI, 1, listOf("1K"))
        "gemini-2.5" in id -> ImageCapabilities(ImageService.GEMINI, 3, listOf("1K"))
        else -> ImageCapabilities(ImageService.GEMINI)
    }
    val openAi = ImageCapabilities(ImageService.OPENAI, if (id == "dall-e-3") 0 else ImageLimits.PER_MESSAGE)
    val url = baseUrl.toHttpUrlOrNull() ?: return openAi
    if (!url.isHttps || url.port != 443) return openAi
    return when (url.host) {
        "api.x.ai" -> if (id.startsWith("grok-imagine")) ImageCapabilities(ImageService.XAI, resolutions = tiers)
            else openAi.copy(maxReferences = 0)
        "ark.cn-beijing.volces.com", "ark.ap-southeast.bytepluses.com" -> {
            val version = id.replace('.', '-')
            val sizes = when {
                "seedream-3-" in version -> listOf("1K")
                "seedream-4-5" in version || "seedream-5-0-lite" in version -> listOf("2K", "4K")
                "seedream-5-" in version -> tiers
                else -> listOf("1K", "2K", "4K")
            }
            ImageCapabilities(ImageService.DOUBAO, if ("t2i" in id) 0 else ImageLimits.PER_MESSAGE, sizes)
        }
        "dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com", "dashscope-us.aliyuncs.com" ->
            if (id.startsWith("qwen-image") && url.encodedPath.trimEnd('/') in
                setOf("", "/compatible-mode/v1", "/api/v1", "/api/v1/services/aigc/multimodal-generation/generation")) {
                ImageCapabilities(ImageService.QWEN, when {
                    id.startsWith("qwen-image-2") || "edit-plus" in id -> 3
                    "edit" in id -> 1
                    else -> 0
                }, tiers)
            } else openAi
        "api.siliconflow.cn", "api.siliconflow.com" -> {
            val edit = listOf("edit", "kontext", "img2img").any { it in id }
            val fixed = "kolors" in id || "schnell" in id
            ImageCapabilities(ImageService.SILICONFLOW, if (edit) 1 else 0,
                if (fixed) listOf("1K") else tiers,
                if ("kolors" in id) listOf("1:1", "9:16", "3:4") else ImageGenerationOptions.SUPPORTED_ASPECT_RATIOS.toList())
        }
        else -> openAi
    }
}

internal fun ImageService.imageEndpoint(base: HttpUrl, edit: Boolean): HttpUrl {
    val target = base.newBuilder()
    if (this == ImageService.QWEN) {
        return target.encodedPath("/api/v1/services/aigc/multimodal-generation/generation").build()
    }
    if (base.encodedPath.endsWith('/')) target.removePathSegment(base.pathSize - 1)
    val separateEdits = this == ImageService.OPENAI || this == ImageService.XAI
    return target.addPathSegments(if (separateEdits && edit) "images/edits" else "images/generations").build()
}

private fun ImageGenerationOptions.dimensions(service: ImageService, model: String, tier: String): String {
    val sizes = when {
        service == ImageService.DOUBAO && tier == "4K" -> listOf("4096x4096", "5504x3040", "4704x3520")
        service == ImageService.DOUBAO && tier == "2K" -> listOf("2048x2048", "2816x1584", "2368x1776")
        service == ImageService.SILICONFLOW && tier == "2K" -> listOf("1328x1328", "1664x928", "1472x1140")
        service == ImageService.SILICONFLOW && model.contains("schnell", true) && aspectRatio == "16:9" -> return "1024x576"
        service == ImageService.SILICONFLOW -> listOf("1024x1024", "1280x720", "1024x768")
        tier == "2K" -> listOf("2048x2048", "2688x1536", "2368x1728")
        else -> listOf("1024x1024", "1280x720", "1280x960")
    }
    val size = when (aspectRatio) {
        "9:16", "16:9" -> sizes[1]
        "3:4", "4:3" -> sizes[2]
        else -> sizes[0]
    }
    val oriented = if (aspectRatio in listOf("9:16", "3:4")) size.split("x").reversed().joinToString("x") else size
    return if (service == ImageService.QWEN) oriented.replace('x', '*') else oriented
}

internal fun ImageCapabilities.vendorImageBody(
    model: String,
    prompt: String,
    options: ImageGenerationOptions,
): JsonObject {
    require(accepts(options))
    val refs = options.referenceImages
    val tier = options.resolution ?: resolutions.first()
    fun data(bytes: ByteArray) = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)
    return buildJsonObject {
        put("model", model)
        if (service != ImageService.QWEN) put("prompt", prompt)
        when (service) {
            ImageService.XAI -> {
                put("n", 1)
                put("resolution", tier.lowercase())
                put("response_format", "b64_json")
                options.aspectRatio?.let { put("aspect_ratio", it) }
                val images = refs.map { buildJsonObject { put("type", "image_url"); put("url", data(it)) } }
                if (images.size == 1) put("image", images.single())
                else if (images.isNotEmpty()) put("images", JsonArray(images))
            }
            ImageService.DOUBAO -> {
                put("size", if (options.aspectRatio == null) tier else options.dimensions(service, model, tier))
                put("response_format", "url")
                if (refs.size == 1) put("image", data(refs.single()))
                else if (refs.isNotEmpty()) putJsonArray("image") { refs.forEach { add(data(it)) } }
            }
            ImageService.SILICONFLOW -> {
                put("image_size", options.dimensions(service, model, tier))
                refs.singleOrNull()?.let { put("image", data(it)) }
            }
            ImageService.QWEN -> {
                putJsonObject("input") {
                    putJsonArray("messages") {
                        addJsonObject {
                            put("role", "user")
                            putJsonArray("content") {
                                refs.forEach { bytes -> addJsonObject { put("image", data(bytes)) } }
                                addJsonObject { put("text", prompt) }
                            }
                        }
                    }
                }
                putJsonObject("parameters") {
                    put("n", 1)
                    if (refs.isEmpty() || options.aspectRatio != null) {
                        put("size", options.dimensions(service, model, tier))
                    }
                }
            }
            else -> error("Expected a JSON image service")
        }
    }
}

internal fun ImageService.imageItem(root: JsonObject): JsonObject {
    require(root["error"] == null || root["error"] == JsonNull)
    if (this == ImageService.QWEN) {
        require(root["code"]?.jsonPrimitive?.contentOrNull.isNullOrBlank())
        val choices = root.getValue("output").jsonObject.getValue("choices").jsonArray
        val parts = choices.single().jsonObject.getValue("message").jsonObject.getValue("content").jsonArray
        val url = parts.mapNotNull { it.jsonObject["image"]?.jsonPrimitive?.contentOrNull }.single()
        return buildJsonObject { put("url", url) }
    }
    val items = if (this == ImageService.SILICONFLOW) root["images"] ?: root.getValue("data") else root.getValue("data")
    return items.jsonArray.single().jsonObject
}
