package io.github.bytejuno.thetacore.chat

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits
import io.github.bytejuno.thetacore.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Read the original only on request. Use the same validation and size budget as a gallery pick. */
internal suspend fun ChatComposerDraft.attachHistoryImage(stillCurrent: () -> Boolean, load: suspend () -> ByteArray?) {
    if (importing || !stillCurrent()) return
    if (images.size >= MAX_USER_IMAGES_PER_MESSAGE) {
        error = R.string.chat_image_limit
        return
    }
    importing = true
    try {
        val item = withContext(Dispatchers.IO) {
            val image = validateAndDecodeAndroidUserImage(requireNotNull(load()))
            PendingUserImage(mimeType = image.mimeType, bytes = image.bytes)
        }
        if (!stillCurrent()) return
        if (images.size < MAX_USER_IMAGES_PER_MESSAGE) {
            images = images + item
            error = null
        } else error = R.string.chat_image_limit
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        if (stillCurrent()) error = R.string.chat_image_unavailable
    } finally {
        importing = false
    }
}

internal fun decodeImage(bytes: ByteArray): Bitmap = decodeImage(bytes, ImageLimits.DIMENSION)

internal fun decodeImage(bytes: ByteArray, maxDimension: Int): Bitmap {
    require(maxDimension > 0)
    require(bytes.size in 1..ImageLimits.BYTES)
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        require(ImageLimits.validDimensions(info.size.width, info.size.height))
        require(info.mimeType in setOf("image/png", "image/jpeg", "image/webp"))
        val longest = maxOf(info.size.width, info.size.height)
        if (longest > maxDimension) {
            decoder.setTargetSize((info.size.width * maxDimension / longest).coerceAtLeast(1),
                (info.size.height * maxDimension / longest).coerceAtLeast(1))
        }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setOnPartialImageListener { false }
    }
}

internal fun normalizeImage(bytes: ByteArray): ByteArray {
    val bitmap = decodeImage(bytes)
    try {
        val output = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                require(count <= ImageLimits.BYTES - length)
                super.write(bytes, offset, length)
            }
            override fun write(value: Int) { require(count < ImageLimits.BYTES); super.write(value) }
        }
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        return output.toByteArray().also { require(it.size in 1..ImageLimits.BYTES) }
    } finally { bitmap.recycle() }
}

internal class ImageAttachments(private val storage: io.github.bytejuno.thetacore.agent.ledger.PrivateImageStore) {
    fun hasAttempt(sessionId: String, callId: String) = storage.hasAttempt(sessionId, callId)
    fun claim(sessionId: String, callId: String) = storage.claim(sessionId, callId)
    fun save(sessionId: String, callId: String, bytes: ByteArray, model: String? = null) = storage.save(sessionId, callId, bytes, model)
    fun read(sessionId: String, callId: String) = storage.read(sessionId, callId)
}
