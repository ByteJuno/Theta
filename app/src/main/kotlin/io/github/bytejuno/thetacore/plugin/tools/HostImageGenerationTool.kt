package io.github.bytejuno.thetacore.plugin.tools

import io.github.bytejuno.thetacore.chat.ImageAttachments
import io.github.bytejuno.thetacore.chat.normalizeImage
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.provider.ProviderSettingsException
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal class HostImageGenerationTool(
    private val attachments: ImageAttachments,
    private val generate: suspend (OpenAiRunSnapshot, String) -> ByteArray = OpenAiImageClient()::generate,
    private val normalize: (ByteArray) -> ByteArray = ::normalizeImage,
    private val generateWithOptions: (suspend (OpenAiRunSnapshot, String, ImageGenerationOptions) -> ByteArray)? = null,
    private val defaultOptions: () -> ImageGenerationOptions = { ImageGenerationOptions() },
    private val readReference: suspend (ToolEnv, String) -> ByteArray? = { env, ref ->
        if (ref.startsWith("private:")) attachments.read(env.sessionId, ref.removePrefix("private:")) else null
    },
    private val normalizeGenerated: (ByteArray) -> ByteArray = normalize,
    internal val configurations: io.github.bytejuno.thetacore.provider.RunModelSnapshots =
        io.github.bytejuno.thetacore.provider.RunModelSnapshots(),
) : Tool {
    override val id = "generate_image"
    override val spec = ToolSpec(id,
        "Generate or edit one image ONLY when the user asks to create, draw, or edit an image. Do not call for writing prompts, explaining image APIs, or discussing images. Supply the visual description as prompt, optional aspect_ratio and resolution, and up to 4 reference_images (private:<call_id> or workspace image file paths). The image is displayed privately in this chat; never retrieve image bytes or URLs into the conversation. This may incur a charge and requires approval. Configuration errors need user action, not another call.",
        Json.parseToJsonElement("""{"type":"object","properties":{"prompt":{"type":"string","minLength":1,"maxLength":8000},"aspect_ratio":{"type":"string","enum":["1:1","16:9","9:16","4:3","3:4","3:2","2:3"]},"resolution":{"type":"string","enum":["1K","2K","4K"]},"reference_images":{"type":"array","maxItems":4,"items":{"type":"string","minLength":1,"maxLength":2048}}},"required":["prompt"],"additionalProperties":false}""").jsonObject,
        risk = ToolRisk.WRITE, idempotent = false, parallelSafe = false,
        exclusiveResource = "host-image-generation", timeoutMs = 240_000)
    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        var submitted = false
        try {
            val prompt = args.getValue("prompt").jsonPrimitive.content
            require(prompt.isNotBlank() && prompt.length <= 8000)
            val aspect = args["aspect_ratio"]?.jsonPrimitive?.contentOrNull
            val resolution = args["resolution"]?.jsonPrimitive?.contentOrNull
            val referencePaths = args["reference_images"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            require(referencePaths.size <= ImageLimits.PER_MESSAGE)
            if (attachments.hasAttempt(env.sessionId, env.callId))
                return ToolResult(IMAGE_ATTEMPTED, isError = true, effect = ToolEffect.UNKNOWN)
            val snapshot = configurations.image(env.runId)
            val caps = imageCapabilities(snapshot.settings.baseUrl, snapshot.protocol, snapshot.settings.model)
            if (!caps.acceptsReferenceCount(referencePaths.size)) {
                val reason = if (referencePaths.isEmpty()) IMAGE_NEEDS_REFERENCE else IMAGE_REFERENCE_LIMIT
                return ToolResult(reason, isError = true, effect = ToolEffect.NONE)
            }
            if ((aspect != null && aspect !in caps.aspects) || (resolution != null && resolution !in caps.resolutions)) {
                return ToolResult(IMAGE_UNSUPPORTED_SIZE, isError = true, effect = ToolEffect.NONE)
            }
            val references = referencePaths.map { ref ->
                val raw = requireNotNull(readReference(env, ref)) { "Missing reference image" }
                normalize(raw)
            }
            val defaults = defaultOptions()
            val options = ImageGenerationOptions(
                aspect ?: defaults.aspectRatio?.takeIf { it in caps.aspects },
                resolution ?: defaults.resolution?.takeIf { it in caps.resolutions },
                references,
            )
            if (!attachments.claim(env.sessionId, env.callId))
                return ToolResult(IMAGE_ATTEMPTED, isError = true, effect = ToolEffect.UNKNOWN)
            currentCoroutineContext().ensureActive()
            submitted = true
            val bytes = normalizeGenerated(generateWithOptions?.invoke(snapshot, prompt, options) ?: generate(snapshot, prompt))
            currentCoroutineContext().ensureActive()
            attachments.save(env.sessionId, env.callId, bytes, snapshot.settings.model)
            return ToolResult(IMAGE_COMPLETE, effect = ToolEffect.APPLIED)
        } catch (error: CancellationException) { throw error }
        catch (_: ProviderSettingsException) {
            return ToolResult(IMAGE_CONFIGURE, isError = true, effect = ToolEffect.NONE)
        } catch (_: Exception) {
            return ToolResult(IMAGE_FAILED, isError = true,
                effect = if (submitted) ToolEffect.UNKNOWN else ToolEffect.NONE)
        }
    }
}
