package io.github.bytejuno.thetacore.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

private const val THINKING_TAIL_LINES = 4
private const val THINKING_TAIL_LINE_HEIGHT_SP = 19

/**
 * Eta-inspired live streaming thinking window: caps live reasoning preview to the newest 4 lines
 * with a soft top fade mask so growing reasoning never shoves the chat scroll position upward.
 * Tapping toggles full-height view; collapses automatically when final answer text begins streaming.
 */
@Composable
internal fun ChatThinkingTail(
    reasoningText: String,
    modelLabel: String?,
    showAssistantLabel: Boolean,
    modifier: Modifier = Modifier,
) {
    if (reasoningText.isBlank()) return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val pulseAlpha = if (motionScale > 0f) {
        val transition = rememberInfiniteTransition()
        val animated by transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 860, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
        )
        animated
    } else 1f
    var expandedFull by remember { mutableStateOf(false) }
    val maxTailHeight = with(LocalDensity.current) {
        (THINKING_TAIL_LINES * THINKING_TAIL_LINE_HEIGHT_SP).sp.toDp()
    }
    val inner: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_chat_thinking),
                    contentDescription = null,
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { alpha = pulseAlpha },
                    tint = colors.primary,
                )
                Text(
                    text = strings.get(R.string.chat_thinking_live),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (!expandedFull) {
                    Text(
                        text = strings.get(R.string.chat_thinking_tap_expand),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                ThetaExpandChevron(expandedFull, Modifier.size(15.dp))
            }
            val textStyle = MaterialTheme.typography.bodySmall.copy(lineHeight = THINKING_TAIL_LINE_HEIGHT_SP.sp)
            if (expandedFull) {
                SelectionContainer {
                    Text(
                        text = reasoningText,
                        style = textStyle,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxTailHeight)
                        .clipToBounds()
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            if (size.height >= maxTailHeight.toPx() - 1f) {
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        0.38f to Color.Black,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.Bottom, unbounded = true),
                    ) {
                        Text(
                            text = reasoningText,
                            style = textStyle,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    ChatAssistantBody {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (showAssistantLabel) ChatAssistantLabel(modelLabel)
            val stateDesc = strings.get(if (expandedFull) R.string.chat_collapse else R.string.chat_expand)
            if (tokens.hyper) {
                val source = remember { MutableInteractionSource() }
                WithSafeSquircle {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .hyperPressScale(true, source)
                            .squircleSurface(color = tokens.capsuleContainer, cornerRadius = tokens.cardCorner)
                            .clickable(role = Role.Button, interactionSource = source, indication = null) {
                                expandedFull = !expandedFull
                            }
                            .semantics { stateDescription = stateDesc },
                    ) { inner() }
                }
            } else {
                val container = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
                Surface(
                    onClick = { expandedFull = !expandedFull },
                    color = container,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .semantics { stateDescription = stateDesc },
                ) { inner() }
            }
        }
    }
}
