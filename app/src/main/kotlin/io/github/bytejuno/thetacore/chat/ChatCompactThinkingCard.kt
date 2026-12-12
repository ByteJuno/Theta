package io.github.bytejuno.thetacore.chat

import top.yukonga.miuix.kmp.squircle.squircleSurface
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable

@Composable
internal fun ChatCompactThinkingCard(indices: List<Int>, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    showAssistantLabel: Boolean = true) {
    val state = snapshot.chat
    val parts = indices.flatMap { state.messages[it].parts }.filter(ContentPart::isTimelineContent)
    val calls = parts.filterIsInstance<ContentPart.ToolCall>()
    val current = calls.firstOrNull { state.records[it.binding.callId]?.state?.terminal == false }
        ?: calls.firstOrNull { state.records[it.binding.callId] == null }
    val working = current != null
    val currentTitle = current?.let { builtinToolTitle(it.name, state.records[it.binding.callId]) }
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    var expanded by rememberSaveable(state.sessionId, state.messageOffset + indices.first()) { mutableStateOf(false) }
    val summary = when {
        working -> strings.get(R.string.chat_shell_working, parts.size)
        parts.all { it is ContentPart.ToolCall } -> strings.get(R.string.chat_tool_steps_completed, calls.size)
        else -> strings.get(R.string.chat_shell_steps, parts.size)
    }
    ChatAssistantBody {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (showAssistantLabel) ChatAssistantLabel(snapshot.models.catalog.model(snapshot.models.catalog.bindings.activeChatModelRef)?.label)
            val content: @Composable () -> Unit = {
                Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThinkingPulse(working)
                    Column(Modifier.weight(1f)) {
                        Text(summary, style = MaterialTheme.typography.labelMedium)
                        if (!expanded && currentTitle != null) {
                            Text(strings.get(currentTitle), style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    ThetaExpandChevron(expanded, Modifier.size(16.dp))
                }
            }
            val cardModifier = Modifier.fillMaxWidth().semantics {
                stateDescription = strings.get(if (expanded) R.string.chat_collapse else R.string.chat_expand)
            }
            if (tokens.hyper) {
                val source = remember { MutableInteractionSource() }
                WithSafeSquircle {
                    Box(cardModifier.hyperPressScale(true, source)
                        .squircleSurface(color = tokens.capsuleContainer, cornerRadius = tokens.cardCorner)
                        .clickable(role = Role.Button, interactionSource = source, indication = null) { expanded = !expanded }) {
                        content()
                    }
                }
            } else {
                val container = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
                Surface(onClick = { expanded = !expanded }, color = container,
                    shape = RoundedCornerShape(16.dp), modifier = cardModifier) { content() }
            }
            ThetaExpandable(expanded) {
                ChatStepTimeline(parts, snapshot, actions, inlineSummary = true)
            }
        }
    }
}

@Composable
private fun ThinkingPulse(working: Boolean) {
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val alpha = if (working && motionScale > 0f) {
        val transition = rememberInfiniteTransition()
        val value by transition.animateFloat(0.35f, 0.9f,
            infiniteRepeatable(tween(1100), RepeatMode.Reverse))
        value
    } else 0.5f
    Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = alpha), CircleShape))
}

/** Groups disclose the sequence; each call owns its own arguments and results. */
@Composable
internal fun ChatStepTimeline(
    parts: List<ContentPart>, snapshot: ChatUiSnapshot, actions: ChatUiActions, inlineSummary: Boolean = false,
) {
    val state = snapshot.chat
    val colors = MaterialTheme.colorScheme
    val steps = parts.filter { it is ContentPart.ToolCall || (it is ContentPart.Reasoning && !it.summary.isNullOrBlank()) }
    Column(Modifier.fillMaxWidth()) {
        steps.forEachIndexed { index, part ->
            val tool = part as? ContentPart.ToolCall
            val active = tool != null && state.records[tool.binding.callId]?.state?.terminal != true
            Box(Modifier.fillMaxWidth().drawBehind {
                val inset = 8.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset
                val y = minOf(size.height / 2, (if (tool == null && inlineSummary) 14.dp else 27.dp).toPx())
                val top = if (index == 0) y else 0f
                val bottom = if (index == steps.lastIndex) y else size.height
                drawLine(colors.outlineVariant, Offset(x, top), Offset(x, bottom), 1.dp.toPx())
                drawCircle(if (active) colors.primary else colors.onSurfaceVariant, 3.dp.toPx(), Offset(x, y))
            }.padding(start = 20.dp, top = 3.dp, bottom = 3.dp)) {
                when (part) {
                    is ContentPart.Reasoning -> if (inlineSummary) SelectionContainer {
                        Text(part.summary.orEmpty(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    } else ChatReasoning(part.summary.orEmpty())
                    is ContentPart.ToolCall -> key(part.binding.callId) {
                        val id = part.binding.callId
                        ToolCard(part, state.records[id], state.toolProgress[id], state.toolInputs[id],
                            state.recoveries[id], snapshot.approval.allowRootLongTerm, actions)
                    }
                    else -> Unit
                }
            }
        }
    }
}
