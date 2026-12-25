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
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaMascot
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator as MiuixCircularProgressIndicator
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator as MiuixInfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults as MiuixProgressIndicatorDefaults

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
internal fun ChatRunIndicator(label: Int, useMascot: Boolean = false) {
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val approval = label == R.string.chat_tool_approval
    val tint = if (approval) colors.error else colors.primary
    val showMascot = useMascot && !approval && LocalStoryName.current == null
    Row(Modifier.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showMascot) {
            ThetaMascot(Modifier.size(22.dp), active = true)
        } else if (tokens.hyper) {
            if (motionScale == 0f || approval) {
                MiuixCircularProgressIndicator(
                    progress = 0.5f,
                    modifier = Modifier.clearAndSetSemantics {},
                    size = 22.dp,
                    strokeWidth = 2.2.dp,
                    colors = MiuixProgressIndicatorDefaults.progressIndicatorColors(
                        foregroundColor = tint,
                        backgroundColor = tint.copy(alpha = 0.2f),
                    ),
                )
            } else {
                MiuixInfiniteProgressIndicator(
                    modifier = Modifier.clearAndSetSemantics {},
                    color = tint,
                    size = 22.dp,
                    strokeWidth = 2.2.dp,
                    orbitingDotSize = 4.dp,
                )
            }
        } else {
            val indicator = Modifier.size(28.dp).clearAndSetSemantics { }
            if (motionScale == 0f || approval) {
                LoadingIndicator(progress = { 0.5f }, modifier = indicator, color = tint)
            } else {
                LoadingIndicator(modifier = indicator, color = tint)
            }
        }
        Text(
            uiStrings().get(label),
            style = MaterialTheme.typography.labelMedium,
            color = if (approval) colors.error else colors.onSurfaceVariant,
        )
    }
}
