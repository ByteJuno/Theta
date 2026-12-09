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
    val working = calls.any { state.records[it.binding.callId]?.state?.terminal != true }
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
                    Text(summary, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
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
                    border = BorderStroke(0.7.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.36f else 0.5f)),
                    shape = RoundedCornerShape(16.dp), modifier = cardModifier) { content() }
            }
            ThetaExpandable(expanded) {
                Column(Modifier.padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    parts.forEach { part ->
                        when (part) {
                            is ContentPart.Reasoning -> part.summary?.let { summaryText ->
                                SelectionContainer { Text(summaryText, style = MaterialTheme.typography.bodySmall) }
                            }
                            is ContentPart.ToolCall -> ToolCard(part, state.records[part.binding.callId],
                                state.toolProgress[part.binding.callId], state.toolInputs[part.binding.callId],
                                state.recoveries[part.binding.callId], snapshot.approval.allowRootLongTerm, actions, expandedByGroup = true)
                            else -> Unit
                        }
                    }
                }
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
