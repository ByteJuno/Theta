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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import io.github.bytejuno.thetacore.ui.theme.ThetaMascot
import io.github.bytejuno.thetacore.ui.theme.ThetaPairedActions
import io.github.bytejuno.thetacore.ui.theme.ThetaSheetHeader
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.tabularNums
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.squircle.squircleSurface

private const val COUNTDOWN_REFRESH_MS = 1_000L
private const val PULSE_DURATION_MS = 1_100

/** Codex-style inline live working block rendered at the tail of the chat transcript. */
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
    useMascot: Boolean = true,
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
        val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f

        var details by remember { mutableStateOf(false) }
        val primary = wakeups.firstOrNull()
        if (details && primary != null) {
            ThetaBottomSheet(onDismissRequest = { details = false }, skipPartiallyExpanded = true) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ThetaSheetHeader(strings.get(R.string.chat_background_tasks), { details = false })
                    if (onHold != null) {
                        ThetaTonalButton(onClick = { onHold(!primary.held) }, modifier = Modifier.fillMaxWidth()) {
                            Text(strings.get(if (primary.held) R.string.task_resume_delivery else R.string.task_hold_delivery))
                        }
                        Text(strings.get(R.string.task_hold_hint), style = MaterialTheme.typography.bodySmall)
                    }
                    wakeups.forEach { task ->
                        key(task.id) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(task.label, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    taskStatus(strings, task, nowMs()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                                val check = strings.get(if (task.awaitingDelivery) R.string.chat_task_retry else R.string.chat_wakeup_check_now)
                                val cancel = strings.get(R.string.chat_wakeup_cancel)
                                ThetaPairedActions(listOfNotNull(check.takeUnless { task.held }, cancel), horizontalPadding = 12.dp) { button ->
                                    if (!task.held) ThetaTextButton({ onCheckNow(task.id) }, button) { Text(check) }
                                    ThetaTextButton({ onCancel(task.id) }, button, contentColor = colors.error) { Text(cancel) }
                                }
                            }
                        }
                    }
                    TaskTrailRows(trail)
                }
            }
        }

        val needsTick = primary != null && (
            primary.createdAtMs != null ||
                (primary.kind == SessionWakeupKind.CONDITION_WATCH && primary.lastCheckedAtMs != null) ||
                (primary.kind != SessionWakeupKind.CONDITION_WATCH &&
                    primary.kind != SessionWakeupKind.PROCESS_EXIT &&
                    primary.triggerAtMs != null)
            )
        var tickNow by remember(primary?.id, primary?.triggerAtMs, primary?.lastCheckedAtMs, primary?.createdAtMs) {
            mutableLongStateOf(nowMs())
        }
        LaunchedEffect(primary?.id, primary?.triggerAtMs, primary?.lastCheckedAtMs, primary?.createdAtMs, needsTick) {
            if (!needsTick) return@LaunchedEffect
            while (true) {
                delay(COUNTDOWN_REFRESH_MS)
                tickNow = nowMs()
            }
        }

        val isLiveMonitor = primary?.isMonitoring == true
        val dotAlpha = if (isLiveMonitor && motionScale > 0f) {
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
        val limitOnly = primary == null && limitReached
        val isErrorState = limitOnly || primary?.blocked == true
        val headerColor = when {
            isErrorState -> colors.error
            primary?.held == true -> colors.onSurfaceVariant
            isLiveMonitor -> colors.primary
            else -> colors.onSurface
        }
        val dotColor = when {
            isErrorState -> colors.error
            primary?.held == true -> colors.onSurfaceVariant
            else -> colors.primary
        }
        val railColor = when {
            isErrorState -> colors.error.copy(alpha = 0.6f)
            isLiveMonitor -> colors.primary.copy(alpha = dotAlpha * 0.65f)
            else -> colors.outlineVariant.copy(alpha = 0.55f)
        }
        val headerLabelRes = when {
            isErrorState -> R.string.chat_wakeup_codex_paused
            primary?.held == true -> R.string.task_held
            primary?.awaitingDelivery == true -> R.string.task_ready
            primary?.kind == SessionWakeupKind.CONDITION_WATCH -> R.string.chat_wakeup_codex_watching
            primary?.kind == SessionWakeupKind.PROCESS_EXIT || primary?.kind == SessionWakeupKind.PROCESS_HEARTBEAT -> R.string.chat_wakeup_codex_running
            primary?.kind == SessionWakeupKind.TIMER -> R.string.chat_wakeup_codex_scheduled
            else -> R.string.chat_wakeup_codex_paused
        }

        val content: @Composable () -> Unit = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth()
                        .then(if (primary != null) Modifier.clickable { details = true }.heightIn(min = 40.dp) else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (primary != null && useMascot && LocalStoryName.current == null) {
                            ThetaMascot(Modifier.size(20.dp), active = isLiveMonitor)
                        } else {
                            Box(Modifier.size(8.dp).background(dotColor.copy(alpha = dotAlpha), CircleShape))
                        }
                        Text(strings.get(headerLabelRes),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = headerColor, modifier = Modifier.weight(1f, fill = false))
                    }
                    if (primary != null && primary.checkCount > 0) {
                        Text(strings.get(R.string.chat_wakeup_check_count, primary.checkCount),
                            style = MaterialTheme.typography.labelMedium.tabularNums(), color = colors.onSurfaceVariant)
                    }
                    primary?.createdAtMs?.let { createdAt ->
                        Text(formatWakeupElapsed(tickNow - createdAt),
                            style = MaterialTheme.typography.labelMedium.tabularNums(), color = colors.onSurfaceVariant)
                    }
                    if (primary != null) {
                        Icon(painterResource(R.drawable.ic_chat_chevron_down), strings.get(R.string.chat_background_tasks),
                            Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                    }
                }

                // Left-rail body matching ChatThinkingTail
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(start = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(1.5.dp)
                            .fillMaxHeight()
                            .background(railColor, CircleShape),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (primary != null) {
                            Text(
                                text = primary.label,
                                modifier = Modifier.clickable { details = true },
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val baseStatus = taskStatus(strings, primary, tickNow)
                            val statusText = if (wakeups.size > 1) {
                                strings.get(R.string.chat_wakeup_status_with_more, baseStatus, wakeups.size - 1)
                            } else baseStatus
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall.tabularNums(),
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag(ChatWaitingUiKeys.STATUS),
                            )
                            if (wakeups.size > 1) {
                                Column(
                                    modifier = Modifier.padding(top = 2.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    wakeups.drop(1).forEach { extra ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(1.dp),
                                            ) {
                                                Text(
                                                    text = extra.label,
                                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                                    color = colors.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = taskStatus(strings, extra, tickNow),
                                                    style = MaterialTheme.typography.labelSmall.tabularNums(),
                                                    color = colors.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            ThetaTextButton(
                                                onClick = { onCancel(extra.id) },
                                                contentColor = colors.onSurfaceVariant,
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = strings.get(R.string.chat_wakeup_cancel),
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (limitReached) {
                            Text(
                                text = strings.get(R.string.chat_wakeup_limit_reached),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.error,
                                modifier = Modifier.testTag(ChatWaitingUiKeys.LIMIT),
                            )
                        }
                        if (primary != null) {
                            ThetaActionGroup(Modifier.padding(top = 2.dp)) {
                                ThetaTextButton(
                                    onClick = { if (primary.held) onHold?.invoke(false) else onCheckNow(primary.id) },
                                    modifier = Modifier.testTag(ChatWaitingUiKeys.CHECK_NOW),
                                    contentColor = colors.primary,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = strings.get(
                                            when {
                                                primary.held -> R.string.task_resume_short
                                                primary.awaitingDelivery -> R.string.chat_task_retry
                                                else -> R.string.chat_wakeup_check_now
                                            },
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                ThetaTextButton(
                                    onClick = { onCancel(primary.id) },
                                    modifier = Modifier.testTag(ChatWaitingUiKeys.CANCEL),
                                    contentColor = colors.error,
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
                }
            }
        }

        val bgColor = if (isLiveMonitor && !primary.held) {
            colors.primary.copy(alpha = if (isDark) 0.09f else 0.055f)
        } else colors.onSurface.copy(alpha = if (isDark) 0.05f else 0.03f)
        if (tokens.hyper) {
            WithSafeSquircle {
                Box(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 2.dp)
                        .squircleSurface(
                            color = bgColor,
                            cornerRadius = thetaCorner(Corner.TILE),
                        )
                        .testTag(ChatWaitingUiKeys.BANNER),
                ) {
                    content()
                }
            }
        } else {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 2.dp)
                    .testTag(ChatWaitingUiKeys.BANNER),
                shape = thetaShape(Corner.TILE),
                color = bgColor,
            ) {
                content()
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
