package io.github.bytejuno.thetacore.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalEnableBlur
import io.github.bytejuno.thetacore.ui.theme.LocalGlassPageBackdrop
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaGlassPanel
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

private const val COUNTDOWN_REFRESH_MS = 1_000L
private const val PULSE_DURATION_MS = 1_100

@Composable
internal fun ChatWaitingBanner(
    wakeups: List<SessionWakeupSummary>,
    limitReached: Boolean,
    onCheckNow: (String) -> Unit,
    onCancel: (String) -> Unit,
    modifier: Modifier = Modifier,
    nowMs: () -> Long = System::currentTimeMillis,
    trail: List<TaskCheckpoint> = emptyList(),
    onHold: ((Boolean) -> Unit)? = null,
) {
    val visible = wakeups.isNotEmpty() || limitReached
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
        exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
    ) {
    if (!visible) return@AnimatedVisibility
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f

    var details by remember { mutableStateOf(false) }
    val primary = wakeups.firstOrNull()
    if (details && primary != null) {
        ThetaBottomSheet(onDismissRequest = { details = false }, skipPartiallyExpanded = true) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(strings.get(R.string.chat_background_tasks), style = MaterialTheme.typography.titleLarge)
                if (onHold != null) {
                    ThetaTextButton(onClick = { onHold(!primary.held) }) {
                        Text(strings.get(if (primary.held) R.string.task_resume_delivery else R.string.task_hold_delivery))
                    }
                    Text(strings.get(R.string.task_hold_hint), style = MaterialTheme.typography.bodySmall)
                }
                wakeups.forEach { task ->
                    androidx.compose.runtime.key(task.id) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(task.label, style = MaterialTheme.typography.titleMedium)
                            Text(taskStatus(strings, task, nowMs()), style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant)
                            Row {
                                if (!task.held) ThetaTextButton(onClick = { onCheckNow(task.id) }) {
                                    Text(strings.get(if (task.awaitingDelivery) R.string.chat_task_retry else R.string.chat_wakeup_check_now))
                                }
                                ThetaTextButton(onClick = { onCancel(task.id) }) {
                                    Text(strings.get(R.string.chat_wakeup_cancel))
                                }
                            }
                        }
                    }
                }
                TaskTrailRows(trail)
            }
        }
    }
    val needsTick = primary != null && (
        primary.kind == SessionWakeupKind.CONDITION_WATCH && primary.lastCheckedAtMs != null ||
            primary.kind != SessionWakeupKind.CONDITION_WATCH &&
            primary.kind != SessionWakeupKind.PROCESS_EXIT &&
            primary.triggerAtMs != null
        )
    var tickNow by remember(primary?.id, primary?.triggerAtMs, primary?.lastCheckedAtMs) { mutableLongStateOf(nowMs()) }
    LaunchedEffect(primary?.id, primary?.triggerAtMs, primary?.lastCheckedAtMs, needsTick) {
        if (!needsTick) return@LaunchedEffect
        while (true) {
            delay(COUNTDOWN_REFRESH_MS)
            tickNow = nowMs()
        }
    }

    val isLiveMonitor = primary?.kind == SessionWakeupKind.CONDITION_WATCH ||
        primary?.kind == SessionWakeupKind.PROCESS_EXIT
    val dotAlpha = if (isLiveMonitor) {
        val transition = rememberInfiniteTransition(label = "")
        val alpha by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = PULSE_DURATION_MS),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "",
        )
        alpha
    } else 1f
    val dotColor = if (primary == null && limitReached) colors.error else colors.primary

    val content: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (primary != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(dotColor.copy(alpha = dotAlpha), CircleShape),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = primary.label,
                            modifier = Modifier.clickable { details = true },
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val baseStatus = taskStatus(strings, primary, tickNow)
                        val statusText = if (wakeups.size > 1) {
                            strings.get(R.string.chat_wakeup_status_with_more, baseStatus, wakeups.size - 1)
                        } else baseStatus
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag(ChatWaitingUiKeys.STATUS),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ThetaTextButton(
                            onClick = { if (primary.held) onHold?.invoke(false) else onCheckNow(primary.id) },
                            modifier = Modifier.testTag(ChatWaitingUiKeys.CHECK_NOW),
                            contentColor = colors.primary,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = strings.get(if (primary.held) R.string.task_resume_short else if (primary.awaitingDelivery) R.string.chat_task_retry else R.string.chat_wakeup_check_now),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        ThetaTextButton(
                            onClick = { onCancel(primary.id) },
                            modifier = Modifier.testTag(ChatWaitingUiKeys.CANCEL),
                            contentColor = colors.onSurfaceVariant,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = strings.get(R.string.chat_wakeup_cancel),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
            if (limitReached) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = if (primary != null) 2.dp else 0.dp),
                ) {
                    if (primary == null) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(dotColor, CircleShape),
                        )
                    }
                    Text(
                        text = strings.get(R.string.chat_wakeup_limit_reached),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        modifier = Modifier.testTag(ChatWaitingUiKeys.LIMIT),
                    )
                }
            }
        }
    }

    if (tokens.hyper) {
        val enableBlur = LocalEnableBlur.current
        val backdrop = LocalGlassPageBackdrop.current
        val tileCorner = thetaCorner(Corner.TILE)
        val shape = remember(tileCorner) { GlassShape(tileCorner) }
        val fallback = Modifier
            .squircleSurface(
                color = if (enableBlur) tokens.composerContainer.copy(alpha = 0.96f) else tokens.composerContainer,
                cornerRadius = tileCorner,
            )
            .squircleBorder(
                0.5.dp,
                colors.outlineVariant.copy(alpha = if (isDark) 0.22f else 0.16f),
                cornerRadius = tileCorner,
            )
        WithSafeSquircle {
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 2.dp)
                    .then(
                        if (enableBlur) Modifier.thetaGlassPanel(
                            backdrop = backdrop,
                            shape = shape,
                            isDark = isDark,
                            fallback = fallback,
                        ) else fallback,
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag(ChatWaitingUiKeys.BANNER),
            ) {
                content()
            }
        }
    } else {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 2.dp)
                .testTag(ChatWaitingUiKeys.BANNER),
            shape = thetaShape(Corner.TILE),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.28f)),
        ) {
            Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                content()
            }
        }
    }
    }
}

private fun taskStatus(strings: io.github.bytejuno.thetacore.UiStrings, task: SessionWakeupSummary, now: Long): String = when {
    task.held -> strings.get(R.string.task_held)
    task.blocked -> strings.get(task.blockedReasonRes ?: R.string.chat_task_blocked)
    task.awaitingDelivery -> strings.get(R.string.chat_task_queued)
    else -> formatWakeupStatus(strings, task, now)
}

private fun formatWakeupStatus(
    strings: io.github.bytejuno.thetacore.UiStrings,
    primary: SessionWakeupSummary,
    nowMs: Long,
): String = when (primary.kind) {
    SessionWakeupKind.CONDITION_WATCH -> {
        val checkedAt = primary.lastCheckedAtMs
        if (checkedAt != null) {
            strings.get(R.string.chat_wakeup_watching_checked_ago, formatWakeupAgo(strings, nowMs - checkedAt))
        } else {
            strings.get(R.string.chat_wakeup_watching_interval, primary.intervalSeconds ?: DEFAULT_WATCH_INTERVAL_SECONDS)
        }
    }
    SessionWakeupKind.PROCESS_EXIT -> strings.get(R.string.chat_wakeup_running_process)
    SessionWakeupKind.TIMER, SessionWakeupKind.PROCESS_HEARTBEAT -> {
        val countdown = formatWakeupCountdown(strings, (primary.triggerAtMs ?: nowMs) - nowMs)
        strings.get(R.string.chat_wakeup_next_check_in, countdown)
    }
}

private fun formatWakeupAgo(strings: io.github.bytejuno.thetacore.UiStrings, elapsedMs: Long): String {
    val totalSeconds = (elapsedMs / 1_000L).coerceAtLeast(0L)
    return when {
        totalSeconds < 3L -> strings.get(R.string.chat_wakeup_ago_just_now)
        totalSeconds < 60L -> strings.get(R.string.chat_wakeup_ago_seconds, totalSeconds)
        else -> strings.get(R.string.chat_wakeup_ago_minutes, totalSeconds / 60L)
    }
}

private fun formatWakeupCountdown(strings: io.github.bytejuno.thetacore.UiStrings, remainingMs: Long): String {
    val totalSeconds = (remainingMs / 1_000L).coerceAtLeast(0L)
    return when {
        totalSeconds < 60L -> strings.get(R.string.chat_wakeup_in_seconds, totalSeconds)
        totalSeconds < 3_600L -> strings.get(R.string.chat_wakeup_in_minutes, totalSeconds / 60L)
        else -> strings.get(
            R.string.chat_wakeup_in_hours,
            totalSeconds / 3_600L,
            (totalSeconds % 3_600L) / 60L,
        )
    }
}
