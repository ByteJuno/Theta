package io.github.bytejuno.thetacore.agent.provider.openai

import java.nio.ByteBuffer
import java.util.Base64
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class ImageService { OPENAI, GEMINI, XAI, DOUBAO, QWEN, SILICONFLOW }

data class ImageCapabilities(
    val service: ImageService,
    val maxReferences: Int = ImageLimits.PER_MESSAGE,
    val resolutions: List<String> = listOf("1K", "2K", "4K"),
    val aspects: List<String> = ImageGenerationOptions.COMMON_ASPECT_RATIOS,
    val requiresReference: Boolean = false,
    internal val siliconFlowChina: Boolean = false,
) {
    fun acceptsReferenceCount(count: Int) = count in (if (requiresReference) 1 else 0)..maxReferences

    fun accepts(options: ImageGenerationOptions) =
        acceptsReferenceCount(options.referenceImages.size) &&
            (options.resolution == null || options.resolution in resolutions) &&
            (options.aspectRatio == null || options.aspectRatio in aspects)
}

private val workspaceHost = Regex(
    """[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?[.](cn-beijing|ap-southeast-1|us-east-1|eu-central-1|ap-northeast-1|cn-hongkong)[.]maas[.]aliyuncs[.]com"""
)

private fun qwenImageCapabilities(id: String, tiers: List<String>): ImageCapabilities {
    fun family(name: String) = id == name || id.startsWith("$name-")
    val maximum = when {
        family("qwen-image-3.5") || family("qwen-image-2.1") -> ImageLimits.PER_MESSAGE
        family("qwen-image-3.0") || family("qwen-image-2.0") || family("qwen-image-edit-plus") -> 3
        family("qwen-image-edit") -> 1
        else -> 0
    }
    val editOnly = family("qwen-image-edit")
    val ratios = if (maximum > 0 && !editOnly) ImageGenerationOptions.SUPPORTED_ASPECT_RATIOS.toList()
        else ImageGenerationOptions.COMMON_ASPECT_RATIOS
    return ImageCapabilities(ImageService.QWEN, maximum, tiers, ratios, requiresReference = editOnly)
}

private const val SF_MOSS = "openmoss-team/moss-image"
private const val SF_SENSE = "sensenova/sensenova-u1.6-8b-mot"

private fun siliconCapabilities(id: String, china: Boolean, tiers: List<String>): ImageCapabilities {
    val qwenEdit = id in setOf("qwen/qwen-image-edit", "qwen/qwen-image-edit-2509")
    val automatic = china && qwenEdit
    val maximum = when {
        china && id == SF_SENSE -> ImageLimits.PER_MESSAGE
        china && id == "qwen/qwen-image-edit-2509" -> 3
        china && id == "kwai-kolors/kolors" -> 1
        listOf("edit", "kontext", "img2img").any { it in id } -> 1
        else -> 0
    }
    val sizes = when {
        automatic -> emptyList()
        china && id == SF_SENSE -> listOf("2K")
        (china && id == SF_MOSS) || "kolors" in id || "schnell" in id -> listOf("1K")
        else -> tiers
    }
    val ratios = when {
        automatic -> emptyList()
        "kolors" in id -> listOf("1:1", "9:16", "3:4")
        china && id in setOf(SF_SENSE, SF_MOSS, "qwen/qwen-image") -> ImageGenerationOptions.SUPPORTED_ASPECT_RATIOS.toList()
        else -> ImageGenerationOptions.COMMON_ASPECT_RATIOS
    }
    return ImageCapabilities(ImageService.SILICONFLOW, maximum, sizes, ratios,
        requiresReference = qwenEdit, siliconFlowChina = china)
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
    val dashScope = url.host in setOf("dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com", "dashscope-us.aliyuncs.com")
    if (protocol in setOf("openai-chat", "openai-responses") && id.startsWith("qwen-image") && (dashScope || workspaceHost.matches(url.host)) &&
        url.encodedPath.trimEnd('/') in setOf("", "/compatible-mode/v1", "/api/v1", "/api/v1/services/aigc/multimodal-generation/generation")
    ) return qwenImageCapabilities(id, tiers)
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
        "api.siliconflow.cn" -> siliconCapabilities(id, url.encodedPath.trimEnd('/') == "/v1", tiers)
        "api.siliconflow.com" -> siliconCapabilities(id, false, tiers)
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
    if (service == ImageService.SILICONFLOW && aspectRatio in listOf("3:2", "2:3")) {
        val size = when (model.lowercase()) {
            SF_SENSE -> "2496x1664"
            SF_MOSS -> "1216x832"
            else -> if (tier == "2K") "1584x1056" else "1152x768"
        }
        return if (aspectRatio == "3:2") size else size.split("x").reversed().joinToString("x")
    }
    if (service == ImageService.QWEN && aspectRatio in listOf("3:2", "2:3")) {
        val (large, small) = if (tier == "2K") 2496 to 1664 else 1152 to 768
        return if (aspectRatio == "3:2") "$large*$small" else "$small*$large"
    }
    val sizes = when {
        service == ImageService.DOUBAO && tier == "4K" -> listOf("4096x4096", "5504x3040", "4704x3520")
        service == ImageService.DOUBAO && tier == "2K" -> listOf("2048x2048", "2816x1584", "2368x1776")
        service == ImageService.SILICONFLOW && model.equals(SF_SENSE, true) -> listOf("2048x2048", "2720x1536", "2336x1760")
        service == ImageService.SILICONFLOW && model.equals(SF_MOSS, true) -> listOf("1024x1024", "1344x768", "1152x896")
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

// The host normalizes references to PNG. Read just the last IHDR, without allocating another bitmap.
private fun ByteArray.qwenEditSize(): String? {
    if (size < 33) return null
    val header = ByteBuffer.wrap(this)
    if (header.long != 0x89504E470D0A1A0AUL.toLong() || header.int != 13 || header.int != 0x49484452) return null
    val width = header.int
    val height = header.int
    if (!ImageLimits.validDimensions(width, height)) return null
    val ratio = (width.toDouble() / height).coerceIn(0.35, 2.85)
    // Leave room for 16-pixel alignment below the 2048² limit, preserving the ratio at the long edge.
    val scale = minOf(2000.0 / sqrt(ratio), 3072.0, 3072.0 / ratio)
    fun align(value: Double) = (value / 16).roundToInt() * 16
    return "${align(scale * ratio)}*${align(scale)}"
}

internal fun ImageCapabilities.vendorImageBody(
    model: String,
    prompt: String,
    options: ImageGenerationOptions,
): JsonObject {
    require(accepts(options))
    val refs = options.referenceImages
    val tier = options.resolution ?: resolutions.firstOrNull()
    fun data(bytes: ByteArray) = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)
    return buildJsonObject {
        put("model", model)
        if (service != ImageService.QWEN) put("prompt", prompt)
        when (service) {
            ImageService.XAI -> {
                put("n", 1)
                put("resolution", requireNotNull(tier).lowercase())
                put("response_format", "b64_json")
                options.aspectRatio?.let { put("aspect_ratio", it) }
                val images = refs.map { buildJsonObject { put("type", "image_url"); put("url", data(it)) } }
                if (images.size == 1) put("image", images.single())
                else if (images.isNotEmpty()) put("images", JsonArray(images))
            }
            ImageService.DOUBAO -> {
                requireNotNull(tier)
                put("size", if (options.aspectRatio == null) tier else options.dimensions(service, model, tier))
                put("response_format", "url")
                if (refs.size == 1) put("image", data(refs.single()))
                else if (refs.isNotEmpty()) putJsonArray("image") { refs.forEach { add(data(it)) } }
            }
            ImageService.SILICONFLOW -> {
                if (tier != null) put("image_size", options.dimensions(service, model, tier))
                if (siliconFlowChina && refs.isNotEmpty()) {
                    putJsonArray("images") {
                        refs.forEach { bytes -> addJsonObject { put("url", data(bytes)) } }
                    }
                } else {
                    refs.singleOrNull()?.let { put("image", data(it)) }
                }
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
                        put("size", options.dimensions(service, model, requireNotNull(tier)))
                    } else if (tier == "2K" && !requiresReference) {
                        refs.last().qwenEditSize()?.let { put("size", it) }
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
