package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaCircularProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

/**
 * Eta-inspired quick reasoning-effort chip on Row 2 of the composer.
 * Single tap toggles when only Off + 1 level exist; otherwise opens a compact picker menu.
 */
@Composable
internal fun ChatThinkingEffortChip(
    currentLevel: String?,
    choices: List<String?>,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (choices.size <= 1) return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    var expanded by remember { mutableStateOf(false) }
    val active = !currentLevel.isNullOrBlank()
    val binaryTarget = remember(choices, currentLevel) {
        if (choices.size == 2 && null in choices) choices.firstOrNull { it != currentLevel } else null
    }
    val displayLevel = currentLevel?.let(::formatReasoningEffortLabel)
    val labelText = if (displayLevel == null) {
        strings.get(R.string.chat_reasoning_chip_off)
    } else {
        strings.get(R.string.chat_reasoning_chip_level, displayLevel)
    }
    val accessibility = strings.get(
        R.string.chat_reasoning_chip_cd,
        displayLevel ?: strings.get(R.string.chat_reasoning_option_off),
    )
    val bgColor = if (active) {
        colors.primary.copy(alpha = if (isDark) 0.20f else 0.12f)
    } else {
        colors.surfaceContainerHighest.copy(alpha = if (isDark) 0.72f else 0.68f)
    }
    val fgColor = if (active) colors.primary else colors.onSurfaceVariant
    val borderColor = if (active) colors.primary.copy(alpha = 0.28f) else colors.outlineVariant.copy(alpha = 0.35f)
    val source = remember { MutableInteractionSource() }
    val handleClick = {
        if (binaryTarget != null) onSelect(binaryTarget) else expanded = true
    }
    val chipInner: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_chat_thinking),
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = fgColor,
            )
            Text(
                text = labelText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = fgColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Box(modifier = modifier.widthIn(max = 112.dp)) {
        Box(
            modifier = Modifier
                .heightIn(min = 44.dp)
                .hyperPressScale(enabled, source)
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    interactionSource = source,
                    indication = null,
                    onClick = handleClick,
                )
                .semantics { contentDescription = accessibility },
            contentAlignment = Alignment.Center,
        ) {
            if (tokens.hyper) {
                WithSafeSquircle {
                    Box(Modifier.squircleSurface(color = bgColor, cornerRadius = 11.dp)) { chipInner() }
                }
            } else {
                Surface(
                    shape = CircleShape,
                    color = bgColor,
                    border = BorderStroke(0.5.dp, borderColor),
                ) { chipInner() }
            }
        }
        ThetaDropdownMenu(
            expanded = expanded && enabled && binaryTarget == null,
            onDismissRequest = { expanded = false },
            offset = DpOffset(0.dp, (-8).dp),
        ) {
            choices.forEach { option ->
                val selected = option == currentLevel
                val optionText = option?.let(::formatReasoningEffortLabel)
                    ?: strings.get(R.string.chat_reasoning_option_off)
                DropdownMenuItem(
                    text = {
                        Text(
                            text = optionText,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.primary else colors.onSurface,
                        )
                    },
                    trailingIcon = if (selected) {
                        {
                            Icon(
                                painter = painterResource(R.drawable.ic_chat_check),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = colors.primary,
                            )
                        }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

/**
 * Eta-inspired context usage circular ring button on Row 2 of the composer.
 * Clicking opens a clean usage & performance popover with one-tap manual context compaction.
 */
@Composable
internal fun ChatContextUsageButton(
    stats: ChatUsageStats,
    contextWindow: Long?,
    compacting: Boolean,
    canCompact: Boolean,
    onCompact: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    var open by remember { mutableStateOf(false) }
    val progress = stats.progress(contextWindow)
    val summary = formatContextSummary(stats.contextTokens, contextWindow)
        ?: if (contextWindow == null) strings.get(R.string.chat_context_no_limit)
        else strings.get(R.string.chat_context_no_usage)
    val ringColor = when {
        progress == null -> colors.onSurfaceVariant.copy(alpha = 0.45f)
        progress >= 0.92f -> colors.error
        progress >= 0.75f -> colors.tertiary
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
                .hyperPressScale(true, source)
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
        ThetaDropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            offset = DpOffset(0.dp, (-8).dp),
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 236.dp, max = 300.dp)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = strings.get(R.string.chat_context_usage_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                    )
                    if (stats.totalTokens > 0L) {
                        Text(
                            text = strings.get(R.string.chat_context_token_unit, formatCompactTokens(stats.totalTokens)),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.primary,
                        )
                    }
                }
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
                StatsPopoverRow(strings.get(R.string.chat_context_current), summary)
                if (stats.hasTokenUsage) {
                    StatsPopoverRow(
                        strings.get(R.string.chat_context_input_tokens),
                        strings.get(R.string.chat_context_token_unit, formatExactTokens(stats.totalInputTokens)),
                    )
                    StatsPopoverRow(
                        strings.get(R.string.chat_context_output_tokens),
                        strings.get(R.string.chat_context_token_unit, formatExactTokens(stats.totalOutputTokens)),
                    )
                    if (stats.totalCacheReadTokens > 0L) {
                        StatsPopoverRow(
                            strings.get(R.string.chat_context_cache_read),
                            strings.get(R.string.chat_context_token_unit, formatExactTokens(stats.totalCacheReadTokens)),
                        )
                        stats.cacheHitPercent?.let { hit ->
                            StatsPopoverRow(
                                strings.get(R.string.chat_context_cache_hit_pct),
                                strings.get(R.string.chat_context_percent_value, hit),
                            )
                        }
                    }
                    if (stats.totalReasoningTokens > 0L) {
                        StatsPopoverRow(
                            strings.get(R.string.chat_context_reasoning_tokens),
                            strings.get(R.string.chat_context_token_unit, formatExactTokens(stats.totalReasoningTokens)),
                        )
                    }
                }
                if (stats.hasPerformanceStats) {
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f))
                    Text(
                        text = strings.get(R.string.chat_context_perf_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                    stats.lastTurnTtftMs?.let { ttft ->
                        StatsPopoverRow(strings.get(R.string.chat_context_ttft), formatCompactDuration(ttft))
                    }
                    stats.tokensPerSecond?.let { tps ->
                        StatsPopoverRow(strings.get(R.string.chat_context_speed), formatTurnSpeedValue(tps))
                    }
                    stats.lastTurnDurationMs?.let { dur ->
                        StatsPopoverRow(strings.get(R.string.chat_context_duration), formatCompactDuration(dur))
                    }
                }
                if (canCompact || compacting) {
                    Spacer(Modifier.size(2.dp))
                    ThetaTonalButton(
                        onClick = {
                            open = false
                            onCompact()
                        },
                        enabled = canCompact && !compacting,
                        cornerRadius = if (tokens.hyper) 12.dp else 14.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(painterResource(R.drawable.ic_chat_compact), null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            strings.get(
                                if (compacting) R.string.chat_context_compacting else R.string.chat_context_compact_action,
                            ),
                        )
                    }
                }
            }
        }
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
    val label = remember(stats) { formatTurnStatsPill(stats) } ?: return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val desc = strings.get(R.string.chat_turn_stats_cd, label)
    Box(modifier = modifier) {
        Surface(
            onClick = { open = !open },
            shape = RoundedCornerShape(10.dp),
            color = colors.surfaceContainerHigh.copy(alpha = 0.65f),
            modifier = Modifier
                .heightIn(min = 32.dp)
                .semantics { contentDescription = desc },
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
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
