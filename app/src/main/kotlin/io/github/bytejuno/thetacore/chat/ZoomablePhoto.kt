package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize

/** At fit scale, a one-finger swipe belongs to the pager. Zoomed images pan inside their actual fitted bounds. */
@Composable
internal fun ZoomablePhoto(bitmap: ImageBitmap, description: String, modifier: Modifier = Modifier) {
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var translation by remember(bitmap) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    fun transform(factor: Float, pan: Offset, anchor: Offset = Offset.Zero) {
        val target = (zoom * factor).coerceIn(1f, 5f)
        val fit = minOf(viewport.width.toFloat() / bitmap.width, viewport.height.toFloat() / bitmap.height)
        val maxX = ((bitmap.width * fit * target - viewport.width) / 2).coerceAtLeast(0f)
        val maxY = ((bitmap.height * fit * target - viewport.height) / 2).coerceAtLeast(0f)
        val next = (translation - anchor) * (target / zoom) + anchor + pan
        translation = Offset(next.x.coerceIn(-maxX, maxX), next.y.coerceIn(-maxY, maxY))
        zoom = target
    }
    val gestures = rememberTransformableState { scale, pan, _ -> transform(scale, pan) }
    Box(modifier.clipToBounds().onSizeChanged {
        viewport = it
        transform(1f, Offset.Zero)
    }.pointerInput(bitmap) {
        detectTapGestures(onDoubleTap = { point ->
            transform(if (zoom > 1f) 1f / zoom else 2.5f, Offset.Zero,
                point - Offset(size.width / 2f, size.height / 2f))
        })
    }.transformable(state = gestures, canPan = { zoom > 1f })) {
        Image(bitmap, description, Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom
            scaleY = zoom
            translationX = translation.x
            translationY = translation.y
        }, contentScale = ContentScale.Fit)
    }
}
