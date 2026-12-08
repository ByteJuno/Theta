package io.github.bytejuno.thetacore.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.chrisbanes.haze.*

// Haze owns the platform RenderEffect and automatically selects its portable fallback.
// The renderer only adds the translucent tint, so software Robolectric canvases stay safe.
private object ChatGlassFactory : HazeEffectFactory<Color> {
    override fun createRenderer(): HazeEffectRenderer<Color> = object : HazeEffectRenderer<Color> {
        override fun HazeEffectDrawScope.draw(style: Color) {
            drawInput()
            drawRect(style.copy(alpha = 0.78f))
        }
    }
}

@Composable
internal fun Modifier.chatHazeEffect(state: HazeState, tint: Color): Modifier =
    hazeEffect(factory = ChatGlassFactory, input = HazeInput.Sources(state), style = tint)
