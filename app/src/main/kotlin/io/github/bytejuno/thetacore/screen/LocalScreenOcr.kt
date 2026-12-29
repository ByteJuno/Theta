package io.github.bytejuno.thetacore.screen

import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.coroutines.resume

internal fun interface LocalScreenOcr {
    suspend fun read(jpeg: ByteArray, width: Int, height: Int): JsonArray
}

internal fun CompactTreeResult.needsLocalText() = !truncated && !containsPassword &&
    kept.count { it.node.text.isNotBlank() || it.node.description.isNotBlank() || it.node.hint.isNotBlank() } < 3

internal fun ocrLine(text: String, bounds: ScreenBounds, w: Int, h: Int, dw: Int, dh: Int): JsonObject? {
    if (!bounds.valid || text.isBlank() || minOf(w, h, dw, dh) <= 0) return null
    fun x(v: Int) = v.coerceIn(0, w).toLong() * dw / w
    fun y(v: Int) = v.coerceIn(0, h).toLong() * dh / h
    if (x(bounds.left) >= x(bounds.right) || y(bounds.top) >= y(bounds.bottom)) return null
    return buildJsonObject {
        put("text", shortScreenText(text.trim(), 100))
        putJsonArray("bounds") { add(x(bounds.left)); add(y(bounds.top)); add(x(bounds.right)); add(y(bounds.bottom)) }
    }
}

internal object ChineseScreenOcr : LocalScreenOcr {
    private val recognizer by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }

    override suspend fun read(jpeg: ByteArray, width: Int, height: Int): JsonArray = withContext(Dispatchers.Default) {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
        val w = bitmap.width
        val h = bitmap.height
        val task = try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
        // Native recognition can outlive the Kotlin timeout. Only release the bitmap on actual completion.
        suspendCancellableCoroutine { continuation ->
            task.addOnCompleteListener { result ->
                bitmap.recycle()
                if (continuation.isActive) {
                    val lines = if (!result.isSuccessful) emptyList() else result.result.textBlocks.asSequence()
                        .flatMap { it.lines.asSequence() }
                        .mapNotNull { line ->
                            val box = line.boundingBox ?: return@mapNotNull null
                            ocrLine(line.text, ScreenBounds(box.left, box.top, box.right, box.bottom), w, h, width, height)
                        }.take(32).toList()
                    continuation.resume(JsonArray(lines))
                }
            }
        }
    }
}
