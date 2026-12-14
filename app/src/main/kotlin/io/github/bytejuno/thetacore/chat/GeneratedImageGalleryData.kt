package io.github.bytejuno.thetacore.chat

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import io.github.bytejuno.thetacore.agent.ledger.Effect
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Status
import io.github.bytejuno.thetacore.agent.ledger.StoredPrivateImage
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*

internal data class GeneratedImageGalleryItem(
    val image: StoredPrivateImage,
    val sessionTitle: String?,
    val prompt: String,
) {
    val key get() = image.callId
}

internal class GalleryActions(
    val sessionId: String?,
    val openSession: (String) -> Unit,
    val attach: ((suspend () -> ByteArray?) -> Unit)?,
    val reusePrompt: ((String) -> Unit)? = null,
)

// Only the original host call owns a gallery entry. A fork keeps its own copy for replay.
internal fun generatedImageGalleryItems(
    stored: List<StoredPrivateImage>,
    recordFor: (String) -> InvocationRecord?,
    sessionTitle: (String) -> String?,
): List<GeneratedImageGalleryItem> {
    val titles = mutableMapOf<String, String?>()
    return stored.mapNotNull { image ->
        val record = recordFor(image.callId) ?: return@mapNotNull null
        if (record.input.sessionId != image.sessionId || record.callId != image.callId ||
            record.input.definition?.builtinToolKey != IMAGE_TOOL_KEY || record.state != Status.SUCCEEDED ||
            record.result?.let { it.text == IMAGE_COMPLETE && it.effect == Effect.APPLIED } != true) return@mapNotNull null
        val prompt = try {
            val value = Json.parseToJsonElement(record.input.argsJson).jsonObject["prompt"] as? JsonPrimitive
            value?.takeIf { it.isString }?.content?.trim().orEmpty()
        } catch (_: IllegalArgumentException) { "" }
        if (image.sessionId !in titles) titles[image.sessionId] = sessionTitle(image.sessionId)
        GeneratedImageGalleryItem(image, titles[image.sessionId], prompt)
    }
}

internal fun List<GeneratedImageGalleryItem>.matchingImages(query: String): List<GeneratedImageGalleryItem> {
    if (query.isBlank()) return this
    val terms = query.trim().split(Regex("""\s+"""))
    return filter { item -> terms.all { word ->
        item.prompt.contains(word, true) || item.sessionTitle.orEmpty().contains(word, true) ||
            item.image.model.orEmpty().contains(word, true)
    } }
}

internal interface GallerySource {
    suspend fun list(): List<GeneratedImageGalleryItem>
    suspend fun read(item: GeneratedImageGalleryItem): ByteArray?
    suspend fun delete(items: List<GeneratedImageGalleryItem>): Int
}

internal class GeneratedImages(private val service: suspend () -> HostToolExecutionService) : GallerySource {
    override suspend fun list(): List<GeneratedImageGalleryItem> {
        val host = service()
        val store = requireNotNull(host.sessionStore)
        return generatedImageGalleryItems(store.privateImages.storedImages(), host.ledger::get) { store.sessionPreview(it).title }
    }

    override suspend fun read(item: GeneratedImageGalleryItem): ByteArray? = with(item.image) {
        requireNotNull(service().sessionStore).privateImages.read(sessionId, callId)
    }

    override suspend fun delete(items: List<GeneratedImageGalleryItem>): Int =
        requireNotNull(service().sessionStore).privateImages.deleteGeneratedImages(items.map { it.image }.toSet())
}

// Limit simultaneous originals while scrolling. Never keep compressed originals in screen state.
private val imageDecoders = Semaphore(2)
internal suspend fun GallerySource.bitmap(item: GeneratedImageGalleryItem, limit: Int) = imageDecoders.withPermit {
    decodeImage(requireNotNull(read(item)), limit)
}

internal fun saveGeneratedImageToPhotos(context: Context, bytes: ByteArray, callId: String): Uri {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "Theta-$callId.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Theta")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(resolver.openOutputStream(uri, "w")).use { it.write(bytes) }
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
        return uri
    } catch (error: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
}
