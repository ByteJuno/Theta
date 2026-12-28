package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import io.github.bytejuno.thetacore.provider.isExplicitOffReasoningLevel
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaAbovePopupMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaCircularProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaOverlayLayerAbove
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaOpaquePopupVisuals
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.squircle.squircleBorder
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
    aboveBoundaryWindowPx: Int = 0,
) {
    if (choices.size <= 1) return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    var expanded by remember { mutableStateOf(false) }
    val hasExplicitOff = remember(choices) {
        choices.any { isExplicitOffReasoningLevel(it) }
    }
    val isCurrentOff = isExplicitOffReasoningLevel(currentLevel)
    val active = if (hasExplicitOff) {
        !isCurrentOff
    } else {
        !currentLevel.isNullOrBlank()
    }
    val binaryTarget = remember(choices, currentLevel) {
        if (choices.size == 2 && null in choices && !hasExplicitOff) choices.firstOrNull { it != currentLevel } else null
    }
    val optionLabel: (String?) -> String = { option ->
        when {
            option == null -> if (hasExplicitOff) strings.get(R.string.reasoning_level_default)
            else strings.get(R.string.chat_reasoning_option_off)
            isExplicitOffReasoningLevel(option) -> strings.get(R.string.reasoning_level_none)
            else -> formatReasoningEffortLabel(strings, option)
        }
    }
    val displayLevel = currentLevel?.let {
        if (isExplicitOffReasoningLevel(it)) null
        else formatReasoningEffortLabel(strings, it)
    }
    val labelText = when {
        isCurrentOff -> strings.get(R.string.chat_reasoning_chip_off)
        currentLevel == null && hasExplicitOff -> strings.get(R.string.chat_reasoning_chip_level, strings.get(R.string.reasoning_level_default))
        displayLevel == null -> strings.get(R.string.chat_reasoning_chip_off)
        else -> strings.get(R.string.chat_reasoning_chip_level, displayLevel)
    }
    val accessibility = strings.get(
        R.string.chat_reasoning_chip_cd,
        optionLabel(currentLevel),
    )
    val bgColor = if (active) {
        colors.primary.copy(alpha = if (isDark) 0.20f else 0.12f)
    } else {
        colors.surfaceContainerHighest.copy(alpha = if (isDark) 0.72f else 0.68f)
    }
    val fgColor = if (active) colors.primary else colors.onSurfaceVariant
    val borderColor = if (active) colors.primary.copy(alpha = 0.28f) else colors.outlineVariant.copy(alpha = 0.35f)
    val source = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    val popupAnchor = rememberGlassPopupAnchor()
    LaunchedEffect(enabled) {
        if (!enabled) expanded = false
    }
    val handleClick = {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (binaryTarget != null) onSelect(binaryTarget) else expanded = true
    }
    val chipInner: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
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
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Box(modifier = modifier.widthIn(max = 112.dp)) {
        Box(
            modifier = Modifier
                .heightIn(min = 36.dp)
                .hyperPressScale(enabled, source)
                .then(
                    if (tokens.hyper) Modifier.glassPopupAnchor(popupAnchor, cornerRadius = thetaCorner(Corner.CONTROL), floating = false)
                    else Modifier,
                )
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
                    Box(
                        Modifier
                            .squircleSurface(color = bgColor, cornerRadius = thetaCorner(Corner.CONTROL))
                            .squircleBorder(0.5.dp, borderColor, cornerRadius = thetaCorner(Corner.CONTROL)),
                    ) { chipInner() }
                }
            } else {
                Surface(
                    shape = CircleShape,
                    color = bgColor,
                    border = BorderStroke(0.5.dp, borderColor),
                ) { chipInner() }
            }
        }
        if (tokens.hyper) {
            // Keep popup mounted so morph-back animation runs smoothly.
            val popupVisuals = thetaOpaquePopupVisuals(colors, isDark)
            val popupSizing = remember(aboveBoundaryWindowPx) {
                if (aboveBoundaryWindowPx > 0) GlassPopupSizing(safeMargin = 8.dp) else GlassPopupSizing()
            }
            ThetaOverlayLayerAbove(aboveBoundaryWindowPx) {
                GlassTransformPopup(
                    show = expanded && enabled && binaryTarget == null,
                    onDismissRequest = { expanded = false },
                    anchor = popupAnchor,
                    backdrop = null,
                    sizing = popupSizing,
                    horizontalAlignment = Alignment.Start,
                    visuals = popupVisuals,
                    gap = if (aboveBoundaryWindowPx > 0) 0.dp else 4.dp,
                    anchorContent = {
                        WithSafeSquircle {
                            Box(
                                Modifier
                                    .squircleSurface(color = bgColor, cornerRadius = thetaCorner(Corner.CONTROL))
                                    .squircleBorder(0.5.dp, borderColor, cornerRadius = thetaCorner(Corner.CONTROL)),
                            ) { chipInner() }
                        }
                    },
                ) {
                    choices.forEach { option ->
                        val selected = option == currentLevel
                        val optionText = optionLabel(option)
                        GlassPopupItem(
                            text = optionText,
                            selected = selected,
                            onClick = {
                                expanded = false
                                onSelect(option)
                            },
                        )
                    }
                }
            }
        } else if (aboveBoundaryWindowPx > 0) {
            ThetaAbovePopupMenu(
                expanded = expanded && enabled && binaryTarget == null,
                onDismissRequest = { expanded = false },
                boundaryTopWindowPx = aboveBoundaryWindowPx,
            ) {
                choices.forEach { option ->
                    val selected = option == currentLevel
                    val optionText = optionLabel(option)
                    ThetaMenuItem(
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
        } else {
            ThetaDropdownMenu(
                expanded = expanded && enabled && binaryTarget == null,
                onDismissRequest = { expanded = false },
                offset = DpOffset(0.dp, (-8).dp),
            ) {
                choices.forEach { option ->
                    val selected = option == currentLevel
                    val optionText = optionLabel(option)
                    ThetaMenuItem(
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
}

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
            modifier = Modifier.hyperPressScale(true, pillSource).heightIn(min = 36.dp)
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
