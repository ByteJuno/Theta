package io.github.bytejuno.thetacore.screen

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream

internal const val SCREEN_IMAGE_BYTES = 384 * 1024
internal const val SCREEN_IMAGE_EDGE = 1200
internal const val SCREEN_ZOOM_EDGE = 1440
internal const val SCREEN_RAW_CAPTURE_BYTES = 48 * 1024 * 1024
internal const val NORMALIZED_COORD_MAX = 999
internal const val FLAG_SECURE_BLACK_NOTICE =
    "Screen capture shows a black protected content area (likely Android FLAG_SECURE on a login, payment, or trading screen). " +
        "Do not retry capturing or tap blindly; pause and ask the user to complete this protected step manually."

private const val SCREEN_JPEG_QUALITY = 75
private const val SCREEN_ZOOM_JPEG_QUALITY = 82
private const val PIXEL_FORMAT_RGBA_8888 = 1
private const val PIXEL_FORMAT_RGBX_8888 = 2

internal fun screenImageSize(width: Int, height: Int, maxEdge: Int = SCREEN_IMAGE_EDGE): Pair<Int, Int> {
    require(width in 1..16384 && height in 1..16384 && width.toLong() * height <= 64_000_000)
    val ratio = minOf(1.0, maxEdge.toDouble() / maxOf(width, height))
    return maxOf(1, (width * ratio).toInt()) to maxOf(1, (height * ratio).toInt())
}

/**
 * Converts a coordinate from either normalized (0..999) or raw display pixel ("screen") space
 * into clamped original display pixels.
 */
internal fun resolveDisplayCoordinate(
    value: Int,
    dimension: Int,
    coordinateSpace: String,
): Int {
    require(dimension in 1..32767) { "Invalid display dimension: $dimension" }
    return when (coordinateSpace) {
        "normalized" -> {
            require(value in 0..NORMALIZED_COORD_MAX) { "Normalized coordinate out of range 0..$NORMALIZED_COORD_MAX: $value" }
            ((value.toLong() * (dimension - 1)) / NORMALIZED_COORD_MAX).toInt().coerceIn(0, dimension - 1)
        }
        "screen" -> value.coerceIn(0, dimension - 1)
        else -> throw IllegalArgumentException("Unsupported coordinateSpace: $coordinateSpace")
    }
}

/**
 * Detect Android SurfaceFlinger FLAG_SECURE blackouts without false positives on dark-mode apps.
 * Samples the content region (excluding top status bar and bottom navigation bar) and returns true
 * only when nearly the entire content area is pure black (RGB <= 8) with virtually no bright text/UI pixels.
 */
internal fun isLikelyFlagSecureBlack(
    width: Int,
    height: Int,
    pixelAt: (x: Int, y: Int) -> Int,
): Boolean {
    if (width < 16 || height < 16) return false
    val startX = (width * 0.04f).toInt().coerceIn(0, width - 1)
    val endX = (width * 0.96f).toInt().coerceIn(startX + 1, width)
    val startY = (height * 0.08f).toInt().coerceIn(0, height - 1)
    val endY = (height * 0.94f).toInt().coerceIn(startY + 1, height)
    val cols = minOf(24, endX - startX)
    val rows = minOf(32, endY - startY)
    var total = 0
    var nonBlack = 0
    var bright = 0
    for (row in 0 until rows) {
        val y = startY + ((row + 0.5f) * (endY - startY) / rows).toInt().coerceIn(0, endY - startY - 1)
        for (col in 0 until cols) {
            val x = startX + ((col + 0.5f) * (endX - startX) / cols).toInt().coerceIn(0, endX - startX - 1)
            val color = pixelAt(x, y)
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            total++
            if (r > 8 || g > 8 || b > 8) nonBlack++
            if (r > 48 || g > 48 || b > 48) bright++
        }
    }
    if (total == 0) return false
    return nonBlack.toFloat() / total <= 0.015f && bright.toFloat() / total <= 0.003f
}

internal fun isLikelyFlagSecureBlack(bitmap: Bitmap): Boolean =
    isLikelyFlagSecureBlack(bitmap.width, bitmap.height) { x, y -> bitmap.getPixel(x, y) }

private fun leInt(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 3].toInt() and 0xFF) shl 24)

private fun isEncodedImageHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 4) return false
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    val b2 = bytes[2].toInt() and 0xFF
    val b3 = bytes[3].toInt() and 0xFF
    // PNG (89 50 4E 47) or JPEG (FF D8) or WEBP (RIFF)
    return (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) ||
        (b0 == 0xFF && b1 == 0xD8) ||
        (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46)
}

internal data class RawScreencapHeader(
    val width: Int,
    val height: Int,
    val format: Int,
    val headerBytes: Int,
)

/**
 * Parses Android `screencap` (without `-p`) raw frame header:
 * little-endian [width, height, format] (12 bytes on API <= 30) or
 * [width, height, format, colorspace] (16 bytes on API 31+).
 * Returns null if the buffer is not a supported raw RGBA/RGBX screencap frame.
 */
internal fun parseRawScreencapHeader(bytes: ByteArray): RawScreencapHeader? {
    if (bytes.size < 16 || isEncodedImageHeader(bytes)) return null
    val w = leInt(bytes, 0)
    val h = leInt(bytes, 4)
    val format = leInt(bytes, 8)
    if (w !in 1..16384 || h !in 1..16384) return null
    if (format != PIXEL_FORMAT_RGBA_8888 && format != PIXEL_FORMAT_RGBX_8888) return null
    val pixelBytes = w.toLong() * h.toLong() * 4L
    if (pixelBytes <= 0L || pixelBytes > SCREEN_RAW_CAPTURE_BYTES - 16L) return null
    val headerBytes = when (bytes.size.toLong()) {
        pixelBytes + 16L -> 16
        pixelBytes + 12L -> 12
        else -> return null
    }
    return RawScreencapHeader(w, h, format, headerBytes)
}

internal fun decodeRawScreencapBitmap(bytes: ByteArray): Bitmap? {
    val header = parseRawScreencapHeader(bytes) ?: return null
    val w = header.width
    val h = header.height
    val pixelCount = w * h
    val pixels = IntArray(pixelCount)
    val opaqueAlpha = header.format == PIXEL_FORMAT_RGBX_8888
    var src = header.headerBytes
    for (i in 0 until pixelCount) {
        val r = bytes[src].toInt() and 0xFF
        val g = bytes[src + 1].toInt() and 0xFF
        val b = bytes[src + 2].toInt() and 0xFF
        val a = if (opaqueAlpha) 0xFF else (bytes[src + 3].toInt() and 0xFF)
        pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        src += 4
    }
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    return try {
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        if (opaqueAlpha) bitmap.setHasAlpha(false)
        bitmap
    } catch (error: Throwable) {
        bitmap.recycle()
        throw error
    }
}

internal fun decodeScreenCapture(
    bytes: ByteArray,
    annotateNodes: List<IndexedScreenNode> = emptyList(),
): ToolResult {
    decodeRawScreencapBitmap(bytes)?.let { bitmap ->
        return try {
            encodeScreenCapture(bitmap, bitmap.width, bitmap.height, annotateNodes)
        } finally {
            bitmap.recycle()
        }
    }
    require(bytes.size <= 16 * 1024 * 1024)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth in 1..16384 && bounds.outHeight in 1..16384 &&
        bounds.outWidth.toLong() * bounds.outHeight <= 64_000_000)
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > SCREEN_IMAGE_EDGE * 2) inSampleSize *= 2
    }
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
    return try {
        encodeScreenCapture(bitmap, bounds.outWidth, bounds.outHeight, annotateNodes)
    } finally {
        bitmap.recycle()
    }
}

internal fun encodeScreenCapture(
    bitmap: Bitmap,
    originalWidth: Int = bitmap.width,
    originalHeight: Int = bitmap.height,
    annotateNodes: List<IndexedScreenNode> = emptyList(),
): ToolResult {
    var current = bitmap
    var annotated = false
    try {
        val (width, height) = screenImageSize(bitmap.width, bitmap.height, SCREEN_IMAGE_EDGE)
        if (width != bitmap.width || height != bitmap.height) current = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val protectedBlack = isLikelyFlagSecureBlack(current)
        if (!protectedBlack && annotateNodes.isNotEmpty()) {
            val marked = ScreenAnnotator.render(current, annotateNodes, originalWidth, originalHeight)
            if (marked != null) {
                if (current !== bitmap) current.recycle()
                current = marked
                annotated = true
            }
        }
        return compressBoundedJpeg(current, initialQuality = SCREEN_JPEG_QUALITY) { outBytes ->
            ToolResult(
                text = if (protectedBlack) FLAG_SECURE_BLACK_NOTICE else "",
                structured = buildJsonObject {
                    put("width", current.width); put("height", current.height)
                    put("originalWidth", originalWidth); put("originalHeight", originalHeight)
                    put("coordinateSpace", "original display pixels")
                    put("normalizedRange", "0..$NORMALIZED_COORD_MAX")
                    if (annotated) put("annotated", true)
                    if (protectedBlack) put("protectedBlackScreen", true)
                },
                effect = ToolEffect.NONE,
            ).withContent(listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", outBytes)))
        }
    } finally { if (current !== bitmap) current.recycle() }
}

/**
 * Computes clamped crop rectangle in source bitmap pixels from original display pixel coordinates.
 */
internal fun computeCropRect(
    x1: Int,
    y1: Int,
    x2: Int,
    y2: Int,
    originalWidth: Int,
    originalHeight: Int,
    bitmapWidth: Int,
    bitmapHeight: Int,
): ScreenBounds {
    val leftDisp = minOf(x1, x2).coerceIn(0, originalWidth - 1)
    val topDisp = minOf(y1, y2).coerceIn(0, originalHeight - 1)
    val rightDisp = maxOf(x1, x2).coerceIn(leftDisp + 1, originalWidth)
    val bottomDisp = maxOf(y1, y2).coerceIn(topDisp + 1, originalHeight)
    val sx = bitmapWidth.toDouble() / originalWidth.toDouble()
    val sy = bitmapHeight.toDouble() / originalHeight.toDouble()
    val left = (leftDisp * sx).toInt().coerceIn(0, bitmapWidth - 1)
    val top = (topDisp * sy).toInt().coerceIn(0, bitmapHeight - 1)
    val right = (rightDisp * sx).toInt().coerceIn(left + 1, bitmapWidth)
    val bottom = (bottomDisp * sy).toInt().coerceIn(top + 1, bitmapHeight)
    return ScreenBounds(left, top, right, bottom)
}

internal fun decodeAndCropScreenRegion(
    bytes: ByteArray,
    x1: Int,
    y1: Int,
    x2: Int,
    y2: Int,
): ToolResult {
    decodeRawScreencapBitmap(bytes)?.let { bitmap ->
        return try {
            cropAndEncodeScreenRegion(bitmap, x1, y1, x2, y2, bitmap.width, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }
    require(bytes.size <= 16 * 1024 * 1024)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth in 1..16384 && bounds.outHeight in 1..16384 &&
        bounds.outWidth.toLong() * bounds.outHeight <= 64_000_000)
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    return try {
        cropAndEncodeScreenRegion(bitmap, x1, y1, x2, y2, bounds.outWidth, bounds.outHeight)
    } finally {
        bitmap.recycle()
    }
}

internal fun cropAndEncodeScreenRegion(
    bitmap: Bitmap,
    x1: Int,
    y1: Int,
    x2: Int,
    y2: Int,
    originalWidth: Int = bitmap.width,
    originalHeight: Int = bitmap.height,
): ToolResult {
    val crop = computeCropRect(x1, y1, x2, y2, originalWidth, originalHeight, bitmap.width, bitmap.height)
    var current = Bitmap.createBitmap(bitmap, crop.left, crop.top, crop.width, crop.height)
    try {
        val (w, h) = screenImageSize(current.width, current.height, SCREEN_ZOOM_EDGE)
        if (w != current.width || h != current.height) {
            val scaled = Bitmap.createScaledBitmap(current, w, h, true)
            current.recycle()
            current = scaled
        }
        val dispLeft = minOf(x1, x2).coerceIn(0, originalWidth - 1)
        val dispTop = minOf(y1, y2).coerceIn(0, originalHeight - 1)
        val dispRight = maxOf(x1, x2).coerceIn(dispLeft + 1, originalWidth)
        val dispBottom = maxOf(y1, y2).coerceIn(dispTop + 1, originalHeight)
        return compressBoundedJpeg(current, initialQuality = SCREEN_ZOOM_JPEG_QUALITY) { outBytes ->
            ToolResult(
                structured = buildJsonObject {
                    put("width", current.width); put("height", current.height)
                    put("originalWidth", originalWidth); put("originalHeight", originalHeight)
                    putJsonArray("regionBounds") { add(dispLeft); add(dispTop); add(dispRight); add(dispBottom) }
                    put("note", "Zoomed region [${dispLeft},${dispTop},${dispRight},${dispBottom}] in original display pixels (${originalWidth}x${originalHeight}).")
                },
                effect = ToolEffect.NONE,
            ).withContent(listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", outBytes)))
        }
    } finally {
        current.recycle()
    }
}

private fun compressBoundedJpeg(
    initial: Bitmap,
    initialQuality: Int = SCREEN_JPEG_QUALITY,
    build: (ByteArray) -> ToolResult,
): ToolResult {
    var current = initial
    var quality = initialQuality
    try {
        while (true) {
            val output = ByteArrayOutputStream()
            check(current.compress(Bitmap.CompressFormat.JPEG, quality, output))
            if (output.size() <= SCREEN_IMAGE_BYTES) return build(output.toByteArray())
            if (quality > 45) quality -= 15 else {
                check(current.width > 1 || current.height > 1)
                val next = Bitmap.createScaledBitmap(current, maxOf(1, current.width / 2), maxOf(1, current.height / 2), true)
                if (current !== initial) current.recycle()
                current = next
                quality = 70
            }
        }
    } finally {
        if (current !== initial) current.recycle()
    }
}
