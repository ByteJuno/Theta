package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.ui.theme.LocalEnableBlur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntSize
import dev.chrisbanes.haze.*

internal data class ChatGlassStyle(val tint: Color, val blurRadius: Dp = 32.dp, val topFade: Boolean = false)

private object ChatGlassFactory : HazeEffectFactory<ChatGlassStyle> {
    override fun createRenderer(): HazeEffectRenderer<ChatGlassStyle> = object : HazeEffectRenderer<ChatGlassStyle> {
        private var graphicsContext: GraphicsContext? = null
        private var inputLayer: GraphicsLayer? = null
        private var lastBlurPx = Float.NaN

        override fun HazeEffectDrawScope.draw(style: ChatGlassStyle) {
            val runtime = this as? HazeEffectRuntimeDrawScope
            val hardware = drawContext.canvas.nativeCanvas.isHardwareAccelerated && runtime != null
            val targetSize = size.roundToIntSize()
            if (hardware && runtime.hasDrawableInput && targetSize.width > 0 && targetSize.height > 0) {
                val context = runtime.requireGraphicsContext()
                if (graphicsContext !== context) {
                    dispose()
                    graphicsContext = context
                }
                val layer = inputLayer ?: context.createGraphicsLayer().also { inputLayer = it }
                layer.record(size = targetSize) {
                    // Target the recording scope, never the original (unfiltered) canvas.
                    val target = this
                    with(runtime) { target.drawInput() }
                }
                val blurPx = style.blurRadius.toPx().coerceAtLeast(0.1f)
                if (blurPx != lastBlurPx) {
                    layer.renderEffect = android.graphics.RenderEffect.createBlurEffect(
                        blurPx, blurPx, android.graphics.Shader.TileMode.CLAMP,
                    ).asComposeRenderEffect()
                    lastBlurPx = blurPx
                }
                clipRect { drawLayer(layer) }
            }
            // Software canvases never sample GraphicsLayers or construct a native RenderEffect.
            if (style.topFade) {
                drawRect(Brush.verticalGradient(listOf(
                    style.tint.copy(alpha = if (hardware) 0.88f else 0.98f),
                    style.tint.copy(alpha = if (hardware) 0.74f else 0.95f),
                )))
            } else drawRect(style.tint.copy(alpha = if (hardware) 0.86f else 0.94f))
        }

        override fun dispose() {
            inputLayer?.let { graphicsContext?.releaseGraphicsLayer(it) }
            inputLayer = null
            graphicsContext = null
            lastBlurPx = Float.NaN
        }
    }
}

@Composable
internal fun Modifier.chatHazeEffect(
    state: HazeState,
    tint: Color,
    topFade: Boolean = false,
    enabled: Boolean = LocalEnableBlur.current,
): Modifier = if (!enabled) {
    background(tint)
} else {
    hazeEffect(factory = ChatGlassFactory, input = HazeInput.Sources(state), style = ChatGlassStyle(tint, topFade = topFade))
}
