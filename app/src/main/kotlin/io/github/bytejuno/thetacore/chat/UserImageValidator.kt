package io.github.bytejuno.thetacore.chat

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID

internal const val MAX_USER_IMAGES_PER_MESSAGE = ImageLimits.PER_MESSAGE
/** Keep each stored user image well within ImagePayloadBudget (64 MiB peak; 4 × 750 KB ≈ 51 MiB, leaving headroom for tool screenshots). */
internal const val SAFE_USER_IMAGE_BYTES = 750_000
private const val SAFE_USER_IMAGE_MAX_EDGE = 2048
internal const val IMAGE_ONLY_GOAL_FALLBACK = "[image]"
internal val ALLOWED_USER_IMAGE_MIMES = setOf("image/jpeg", "image/png", "image/webp")

internal class PendingUserImage(
    val localId: String = UUID.randomUUID().toString(),
    val mimeType: String,
    bytes: ByteArray,
) {
    val bytes: ByteArray = bytes.copyOf()
        get() = field.copyOf()
    val sizeBytes: Int = bytes.size
    override fun toString() = "PendingUserImage(localId=$localId, mimeType=$mimeType, sizeBytes=$sizeBytes)"
}

internal class ValidatedUserImage(
    val mimeType: String,
    val width: Int,
    val height: Int,
    bytes: ByteArray,
) {
    val bytes: ByteArray = bytes.copyOf()
        get() = field.copyOf()
}

internal fun readBoundedImageStream(input: InputStream, maxBytes: Int = ImageLimits.BYTES): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        if (out.size() + read > maxBytes) {
            throw IllegalArgumentException("Image exceeds maximum allowed byte size")
        }
        out.write(buffer, 0, read)
    }
    val bytes = out.toByteArray()
    require(bytes.isNotEmpty()) { "Empty image stream" }
    return bytes
}

/**
 * Validates and fully decodes a user-supplied image using Android's [ImageDecoder] header
 * callback (MIME type + dimensions against [ImageLimits]) and software pixel decoding
 * (rejecting partial/corrupt streams) before storing into SQLite.
 */
internal fun validateAndDecodeAndroidUserImage(bytes: ByteArray): ValidatedUserImage {
    require(bytes.size in 1..ImageLimits.BYTES) { "Image size out of bounds" }
    var detectedMime: String? = null
    var headerWidth = 0
    var headerHeight = 0
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val mime = info.mimeType.lowercase(Locale.ROOT)
        require(mime in ALLOWED_USER_IMAGE_MIMES) { "Unsupported image MIME type" }
        require(ImageLimits.validDimensions(info.size.width, info.size.height)) {
            "Image dimensions exceed safety limits"
        }
        detectedMime = mime
        headerWidth = info.size.width
        headerHeight = info.size.height
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setOnPartialImageListener { false }
    }
    try {
        val width = headerWidth.takeIf { it > 0 } ?: bitmap.width
        val height = headerHeight.takeIf { it > 0 } ?: bitmap.height
        require(ImageLimits.validDimensions(bitmap.width, bitmap.height) && ImageLimits.validDimensions(width, height)) {
            "Decoded image dimensions exceed limits"
        }
        val mime = requireNotNull(detectedMime) { "Unsupported image MIME type" }
        if (bytes.size <= SAFE_USER_IMAGE_BYTES) {
            return ValidatedUserImage(mime, width, height, bytes)
        }
        val compact = compressBitmapWithinBudget(bitmap, SAFE_USER_IMAGE_BYTES)
        return ValidatedUserImage("image/jpeg", compact.first, compact.second, compact.third)
    } finally {
        bitmap.recycle()
    }
}

private fun compressBitmapWithinBudget(source: Bitmap, maxBytes: Int): Triple<Int, Int, ByteArray> {
    var working = source
    var ownsWorking = false
    try {
        val maxEdge = maxOf(working.width, working.height)
        if (maxEdge > SAFE_USER_IMAGE_MAX_EDGE) {
            val scale = SAFE_USER_IMAGE_MAX_EDGE.toFloat() / maxEdge.toFloat()
            val targetW = (working.width * scale).toInt().coerceAtLeast(1)
            val targetH = (working.height * scale).toInt().coerceAtLeast(1)
            working = Bitmap.createScaledBitmap(working, targetW, targetH, true)
            ownsWorking = working !== source
        }
        for (quality in listOf(84, 72, 60, 48, 36)) {
            val out = ByteArrayOutputStream()
            if (working.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() in 1..maxBytes) {
                return Triple(working.width, working.height, out.toByteArray())
            }
        }
        // Final smaller resize pass for extremely dense images.
        val halfW = (working.width / 2).coerceAtLeast(1)
        val halfH = (working.height / 2).coerceAtLeast(1)
        val smaller = Bitmap.createScaledBitmap(working, halfW, halfH, true)
        try {
            val out = ByteArrayOutputStream()
            require(smaller.compress(Bitmap.CompressFormat.JPEG, 70, out) && out.size() in 1..maxBytes) {
                "Image exceeds safe payload budget"
            }
            return Triple(smaller.width, smaller.height, out.toByteArray())
        } finally {
            if (smaller !== working) smaller.recycle()
        }
    } finally {
        if (ownsWorking) working.recycle()
    }
}

internal fun encodeCameraBitmapToPng(bitmap: Bitmap): ValidatedUserImage {
    require(ImageLimits.validDimensions(bitmap.width, bitmap.height)) { "Camera image exceeds safety limits" }
    val out = object : ByteArrayOutputStream() {
        override fun write(b: ByteArray, off: Int, len: Int) {
            require(count <= ImageLimits.BYTES - len) { "Encoded camera image exceeds safety limit" }
            super.write(b, off, len)
        }
        override fun write(b: Int) {
            require(count < ImageLimits.BYTES) { "Encoded camera image exceeds safety limit" }
            super.write(b)
        }
    }
    val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    require(ok) { "Could not encode camera bitmap" }
    val bytes = out.toByteArray()
    require(bytes.size in 1..ImageLimits.BYTES) { "Encoded camera image out of bounds" }
    if (bytes.size <= SAFE_USER_IMAGE_BYTES) {
        return ValidatedUserImage("image/png", bitmap.width, bitmap.height, bytes)
    }
    val compact = compressBitmapWithinBudget(bitmap, SAFE_USER_IMAGE_BYTES)
    return ValidatedUserImage("image/jpeg", compact.first, compact.second, compact.third)
}
