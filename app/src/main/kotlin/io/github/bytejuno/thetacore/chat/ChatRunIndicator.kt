package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.uiStrings

internal fun chatRunIndicatorLabel(state: ChatState): Int? {
    if (!state.active) return null
    val visibleCalls = state.messages.flatMap { it.parts }.filterIsInstance<ContentPart.ToolCall>()
    if (visibleCalls.any { call ->
        val record = state.records[call.binding.callId]
        record == null || record.pending != null || !record.state.terminal
    }) return null
    return if (state.records.values.any { it.pending != null }) R.string.chat_tool_approval else R.string.chat_running
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ChatRunIndicator(label: Int) {
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val indicator = Modifier.size(28.dp).clearAndSetSemantics { }
        if (motionScale == 0f || label == R.string.chat_tool_approval) {
            LoadingIndicator(progress = { 0.5f }, modifier = indicator, color = colors.primary)
        } else {
            LoadingIndicator(modifier = indicator, color = colors.primary)
        }
        Text(uiStrings().get(label), style = MaterialTheme.typography.labelMedium,
            color = if (label == R.string.chat_tool_approval) colors.error else colors.onSurfaceVariant)
    }
}
