package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaCircularProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings

/**
 * Eta-inspired context usage circular ring button on Row 2 of the composer.
 * Clicking opens the session usage and summary sheet with one-tap manual context compaction.
 */
@Composable
internal fun ChatContextUsageButton(
    state: ChatState,
    actions: ChatUiActions,
    stats: ChatUsageStats,
    contextWindow: Long?,
    compacting: Boolean,
    canCompact: Boolean,
    modifier: Modifier = Modifier,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var open by remember(state.sessionId) { mutableStateOf(false) }
    val progress = stats.progress(contextWindow)
    val summary = formatContextSummary(stats.contextTokens, contextWindow)
        ?: if (state.requests.items.isNotEmpty()) strings.get(R.string.insights_missing)
        else if (contextWindow == null) strings.get(R.string.chat_context_no_limit)
        else strings.get(R.string.chat_context_no_usage)
    val ringColor = when {
        progress == null -> colors.onSurfaceVariant.copy(alpha = 0.45f)
        progress >= 0.92f -> colors.error
        progress >= CONTEXT_WARNING_RATIO -> colors.tertiary
        else -> colors.onSurfaceVariant.copy(alpha = 0.65f)
    }
    val trackColor = colors.onSurfaceVariant.copy(alpha = 0.16f)
    val source = remember { MutableInteractionSource() }
    val desc = strings.get(R.string.chat_context_usage_cd, summary)
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .thetaPress(true, source)
                .clickable(
                    role = Role.Button,
                    interactionSource = source,
                    indication = null,
                    onClick = { open = true },
                )
                .semantics { contentDescription = desc },
            contentAlignment = Alignment.Center,
        ) {
            if (compacting) {
                ThetaCircularProgress(size = 16.dp, strokeWidth = 2.dp)
            } else {
                Canvas(Modifier.size(18.dp)) {
                    val strokePx = 2.dp.toPx()
                    val stroke = Stroke(width = strokePx, cap = StrokeCap.Round)
                    drawArc(
                        color = trackColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = stroke,
                    )
                    val sweep = ((progress ?: 0.08f).coerceIn(0.06f, 1f)) * 360f
                    drawArc(
                        color = ringColor,
                        startAngle = -90f,
                        sweepAngle = sweep,
                        useCenter = false,
                        style = stroke,
                    )
                }
            }
        }
    }
    if (open) key(state.sessionId) {
        ChatContextSheet(state, actions, stats, contextWindow, canCompact) { open = false }
    }
}

/**
 * Eta-inspired compact performance pill shown on the latest completed assistant reply action row.
 */
@Composable
internal fun ChatTurnStatsPill(
    stats: ChatUsageStats,
    modifier: Modifier = Modifier,
) {
    val labels = remember(stats) { turnStatsLabels(stats) }
    val label = labels.firstOrNull() ?: return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val desc = strings.get(R.string.chat_turn_stats_cd, label)
    val pillSource = remember { MutableInteractionSource() }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall
    Box(modifier = modifier) {
        Surface(
            onClick = { open = !open },
            interactionSource = pillSource,
            shape = thetaShape(Corner.CONTROL),
            color = androidx.compose.ui.graphics.Color.Transparent,
            modifier = Modifier.thetaPress(true, pillSource).heightIn(min = 36.dp)
                .semantics { contentDescription = desc },
        ) {
            BoxWithConstraints(Modifier.padding(horizontal = 4.dp), contentAlignment = Alignment.CenterEnd) {
                val fitting = labels.firstOrNull {
                    measurer.measure(it, style, softWrap = false).size.width <= constraints.maxWidth
                }
                if (fitting != null) Text(fitting, style = style, color = colors.onSurfaceVariant, maxLines = 1)
                else Icon(painterResource(R.drawable.ic_chat_task), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            }
        }
        ThetaDropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            offset = DpOffset(0.dp, (-6).dp),
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 210.dp, max = 260.dp)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = strings.get(R.string.chat_context_perf_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                )
                io.github.bytejuno.thetacore.ui.theme.ThetaDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
                if (stats.lastTurnRequests > 0) StatsPopoverRow(strings.get(R.string.insights_model_calls), stats.lastTurnRequests.toString())
                stats.lastTurnModelMs?.let { StatsPopoverRow(strings.get(R.string.insights_model_time), formatCompactDuration(it)) }
                stats.lastTurnTtftMs?.let { ttft ->
                    StatsPopoverRow(strings.get(R.string.chat_context_ttft), formatCompactDuration(ttft))
                }
                stats.tokensPerSecond?.let { tps ->
                    StatsPopoverRow(strings.get(R.string.chat_context_speed), formatTurnSpeedValue(tps))
                }
                stats.lastTurnDurationMs?.let { dur ->
                    StatsPopoverRow(strings.get(R.string.chat_context_duration), formatCompactDuration(dur))
                }
                stats.lastTurnOutputTokens?.let { out ->
                    StatsPopoverRow(
                        strings.get(R.string.chat_context_output_tokens),
                        strings.get(R.string.chat_context_token_unit, formatExactTokens(out)),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsPopoverRow(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurface,
            maxLines = 1,
        )
    }
}
