package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

private const val COUNTDOWN_REFRESH_MS = 1_000L

@Composable
internal fun ChatWaitingBanner(
    wakeups: List<SessionWakeupSummary>,
    limitReached: Boolean,
    onCheckNow: (String) -> Unit,
    onCancel: (String) -> Unit,
    modifier: Modifier = Modifier,
    nowMs: () -> Long = System::currentTimeMillis,
) {
    if (wakeups.isEmpty() && !limitReached) return
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val background = (if (isDark) colors.surfaceContainerHigh else colors.secondaryContainer).copy(alpha = 0.92f)
    val foreground = if (!tokens.hyper && !isDark) colors.onSecondaryContainer else colors.onSurfaceVariant
    val borderColor = colors.outlineVariant.copy(alpha = 0.30f)

    val primary = wakeups.firstOrNull()
    val hasCountdown = primary?.triggerAtMs != null
    var tickNow by remember(primary?.id, primary?.triggerAtMs) { mutableLongStateOf(nowMs()) }
    LaunchedEffect(primary?.id, primary?.triggerAtMs, hasCountdown) {
        if (!hasCountdown) return@LaunchedEffect
        while (true) {
            delay(COUNTDOWN_REFRESH_MS)
            tickNow = nowMs()
        }
    }

    val content: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (primary != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Column(modifier = Modifier.weight(1f).padding(vertical = 2.dp)) {
                        val headline = when {
                            primary.kind == SessionWakeupKind.PROCESS_EXIT || primary.triggerAtMs == null ->
                                strings.get(R.string.chat_wakeup_waiting_process, primary.label)
                            else -> {
                                val countdown = formatWakeupCountdown(strings, primary.triggerAtMs - tickNow)
                                strings.get(R.string.chat_wakeup_waiting_timer, primary.label, countdown)
                            }
                        }
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.labelMedium,
                            color = foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (wakeups.size > 1) {
                            Text(
                                text = strings.get(R.string.chat_wakeup_waiting_more, wakeups.size - 1),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    ThetaTextButton(
                        onClick = { onCheckNow(primary.id) },
                        modifier = Modifier.testTag(ChatWaitingUiKeys.CHECK_NOW),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = strings.get(R.string.chat_wakeup_check_now),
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
            if (limitReached) {
                Text(
                    text = strings.get(R.string.chat_wakeup_limit_reached),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                    modifier = Modifier.padding(vertical = 2.dp).testTag(ChatWaitingUiKeys.LIMIT),
                )
            }
        }
    }

    val bannerModifier = modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp)
        .testTag(ChatWaitingUiKeys.BANNER)
    if (tokens.hyper) {
        WithSafeSquircle {
            Column(
                bannerModifier
                    .squircleSurface(color = background, cornerRadius = thetaCorner(Corner.TILE))
                    .squircleBorder(0.5.dp, borderColor, cornerRadius = thetaCorner(Corner.TILE))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                content = { content() },
            )
        }
    } else {
        Surface(
            modifier = bannerModifier,
            shape = thetaShape(Corner.TILE),
            color = background,
            border = BorderStroke(0.5.dp, borderColor),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), content = { content() })
        }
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
