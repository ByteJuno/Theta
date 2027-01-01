package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import io.github.bytejuno.thetacore.chat.markdown.MarkdownText
import io.github.bytejuno.thetacore.chat.markdown.MarkdownTone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.animation.animateContentSize
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.style.TextOverflow
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.thetaContentSizeSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.chat.markdown.rememberThetaMarkdownStyle
import io.github.bytejuno.thetacore.ui.theme.MessageTextSize
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.markdown.chatStepStyle
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.uiStrings

private const val THINKING_TAIL_LINES = 3

@Composable
internal fun ChatThinkingTail(
    reasoningText: String,
    modelLabel: String?,
    showAssistantLabel: Boolean,
    modifier: Modifier = Modifier,
    showPreview: Boolean = true,
) {
    if (reasoningText.isBlank()) return
    ChatAssistantBody {
        Column(modifier) {
            if (showAssistantLabel) ChatAssistantLabel(modelLabel, active = true)
            ChatReasoning(reasoningText, live = true, showLivePreview = showPreview)
        }
    }
}

/** A single disclosure for live, saved, and inline thoughts. The timeline supplies its own icon. */
@Composable
internal fun ChatReasoning(summary: String, inline: Boolean = false, live: Boolean = false,
    custom: MatchedChatPart? = null, showLivePreview: Boolean = true) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    var expanded by rememberSaveable(if (live) null else summary) { mutableStateOf(false) }
    val preview = if (live || expanded) "" else remember(summary) { thoughtPreview(summary) }
    val title = when {
        live -> strings.get(R.string.chat_thinking_live)
        preview.isNotBlank() -> preview
        else -> strings.get(R.string.timeline_reasoning)
    }
    val tint = if (live) colors.primary else colors.onSurfaceVariant
    Column(Modifier.fillMaxWidth().animateContentSize(thetaContentSizeSpec(tokens.uiStyle))) {
        Row(
            Modifier.fillMaxWidth().timelineToggle(expanded) { expanded = !expanded }.heightIn(min = TimelineRowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!inline) {
                val pulse = rememberPulseAlpha(live)
                Box(Modifier.width(18.dp), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_chat_thinking), null,
                        Modifier.size(14.dp).graphicsLayer { alpha = pulse }, tint = tint)
                }
            }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium.chatStepStyle(),
                color = tint, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            ThetaExpandChevron(expanded, Modifier.padding(end = 4.dp).size(13.dp))
        }
        if (expanded || (live && showLivePreview)) {
            val body = Modifier.fillMaxWidth().padding(start = if (inline) 0.dp else 26.dp, end = 8.dp, bottom = 6.dp)
            if (expanded) {
                Box(body) {
                    if (custom != null) custom.renderer.Render(custom.view) else MarkdownText(summary, MarkdownTone.Thinking)
                }
            } else MessageTextSize {
                val style = rememberThetaMarkdownStyle(MarkdownTone.Thinking).body
                val maxHeight = with(LocalDensity.current) { style.lineHeight.toDp() * THINKING_TAIL_LINES }
                Box(body.heightIn(max = maxHeight).clipToBounds()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        if (size.height >= maxHeight.toPx() - 1f) {
                            drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.36f to Color.Black),
                                blendMode = BlendMode.DstIn)
                        }
                    }) {
                    // Bound measurement work on every token. Expansion still selects the entire original.
                    Text(summary.takeLast(1024).dropWhile { it.isLowSurrogate() },
                        Modifier.fillMaxWidth().wrapContentHeight(align = Alignment.Bottom, unbounded = true),
                        style = style)
                }
            }
        }
    }
}
