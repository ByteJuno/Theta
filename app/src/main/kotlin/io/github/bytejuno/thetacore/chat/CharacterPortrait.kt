package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import io.github.bytejuno.thetacore.R
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keep only a small, newly encoded image. No source metadata or full-size image goes into SQLite. */
internal fun characterPortrait(bytes: ByteArray): ByteArray {
    require(bytes.size in 1..32 * 1024 * 1024)
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    require(options.outWidth in 1..16384 && options.outHeight in 1..16384 &&
        options.outWidth.toLong() * options.outHeight <= 64_000_000)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    val side = maxOf(options.outWidth, options.outHeight)
    while (side / options.inSampleSize > 448) options.inSampleSize *= 2
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
    try {
        val scale = minOf(1f, 224f / maxOf(bitmap.width, bitmap.height))
        val thumbnail = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        try {
            val out = ByteArrayOutputStream()
            require(thumbnail.compress(Bitmap.CompressFormat.PNG, 100, out) && out.size() in 1..262144)
            return out.toByteArray()
        } finally { if (thumbnail !== bitmap) thumbnail.recycle() }
    } finally { bitmap.recycle() }
}

@Composable
internal fun rememberPortrait(bytes: ByteArray?): ImageBitmap? = key(bytes) {
    produceState<ImageBitmap?>(null) {
        if (bytes != null) value = withContext(Dispatchers.Default) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth in 1..224 && bounds.outHeight in 1..224) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            } else null
        }
    }.value
}

internal val LocalStoryPortrait = compositionLocalOf<ImageBitmap?> { null }

@Composable
internal fun CharacterAvatar(name: String, bytes: ByteArray?, modifier: Modifier) {
    StoryAvatar(name, rememberPortrait(bytes), modifier)
}

@Composable
internal fun StoryAvatar(name: String, bitmap: ImageBitmap?, modifier: Modifier, small: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when (Math.floorMod(name.hashCode(), 3)) {
        0 -> colors.primaryContainer to colors.onPrimaryContainer
        1 -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.tertiaryContainer to colors.onTertiaryContainer
    }
    Surface(modifier, shape = CircleShape, color = background, contentColor = foreground) {
        Box(contentAlignment = Alignment.Center) {
            val image = bitmap
            when {
                image != null -> Image(image, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                name.isBlank() -> Icon(thetaIconPainter(R.drawable.ic_settings_persona), null)
                else -> Text(name.substring(0, name.offsetByCodePoints(0, 1)), fontWeight = FontWeight.SemiBold,
                    style = if (small) MaterialTheme.typography.labelSmall else MaterialTheme.typography.headlineSmall, maxLines = 1)
            }
        }
    }
}
