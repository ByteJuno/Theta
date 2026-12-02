package io.github.bytejuno.thetacore.screen

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream

internal const val SCREEN_IMAGE_BYTES = 768 * 1024
internal const val SCREEN_IMAGE_EDGE = 1600
internal const val FLAG_SECURE_BLACK_NOTICE =
    "Screen capture shows a black protected content area (likely Android FLAG_SECURE on a login, payment, or trading screen). " +
        "Do not retry capturing or tap blindly; pause and ask the user to complete this protected step manually."

internal fun screenImageSize(width: Int, height: Int): Pair<Int, Int> {
    require(width in 1..16384 && height in 1..16384 && width.toLong() * height <= 64_000_000)
    val ratio = minOf(1.0, SCREEN_IMAGE_EDGE.toDouble() / maxOf(width, height))
    return maxOf(1, (width * ratio).toInt()) to maxOf(1, (height * ratio).toInt())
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

internal fun decodeScreenCapture(bytes: ByteArray): ToolResult {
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
    return try { encodeScreenCapture(bitmap, bounds.outWidth, bounds.outHeight) } finally { bitmap.recycle() }
}

internal fun encodeScreenCapture(bitmap: Bitmap, originalWidth: Int = bitmap.width, originalHeight: Int = bitmap.height): ToolResult {
    var current = bitmap
    try {
        val (width, height) = screenImageSize(bitmap.width, bitmap.height)
        if (width != bitmap.width || height != bitmap.height) current = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val protectedBlack = isLikelyFlagSecureBlack(current)
        var quality = 85
        while (true) {
            val output = ByteArrayOutputStream()
            check(current.compress(Bitmap.CompressFormat.JPEG, quality, output))
            if (output.size() <= SCREEN_IMAGE_BYTES) return ToolResult(
                text = if (protectedBlack) FLAG_SECURE_BLACK_NOTICE else "",
                structured = buildJsonObject {
                    put("width", current.width); put("height", current.height)
                    put("originalWidth", originalWidth); put("originalHeight", originalHeight)
                    put("coordinateSpace", "original display pixels")
                    if (protectedBlack) put("protectedBlackScreen", true)
                },
                effect = ToolEffect.NONE,
            ).withContent(listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", output.toByteArray())))
            if (quality > 45) quality -= 20 else {
                check(current.width > 1 || current.height > 1)
                val next = Bitmap.createScaledBitmap(current, maxOf(1, current.width / 2), maxOf(1, current.height / 2), true)
                if (current !== bitmap) current.recycle()
                current = next; quality = 75
            }
        }
    } finally { if (current !== bitmap) current.recycle() }
}
