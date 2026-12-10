package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.ThetaCircularProgress
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator as MiuixCircularProgressIndicator
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator as MiuixInfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults as MiuixProgressIndicatorDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun ChatToolPill(title: String, state: Int, expand: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val failed = state in setOf(R.string.chat_tool_failed, R.string.chat_tool_unknown, R.string.chat_tool_rejected)
    val foreground = if (failed) colors.onErrorContainer else tokens.onCapsule
    val background = if (failed) colors.errorContainer else tokens.capsuleContainer
    val rowContent: @Composable () -> Unit = {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = if (tokens.hyper) 14.dp else 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state == R.string.chat_tool_running || state == R.string.chat_tool_pending) {
                if (tokens.hyper) {
                    if (motionScale == 0f) {
                        MiuixCircularProgressIndicator(
                            progress = 0.65f,
                            size = 14.dp,
                            strokeWidth = 1.8.dp,
                            colors = MiuixProgressIndicatorDefaults.progressIndicatorColors(
                                foregroundColor = colors.primary,
                                backgroundColor = colors.primary.copy(alpha = 0.2f),
                            ),
                        )
                    } else {
                        MiuixInfiniteProgressIndicator(
                            color = colors.primary,
                            size = 14.dp,
                            strokeWidth = 1.8.dp,
                            orbitingDotSize = 3.dp,
                        )
                    }
                } else {
                    ThetaCircularProgress(Modifier, size = 13.dp, strokeWidth = 2.dp, color = colors.primary)
                }
            } else {
                // The localized state label carries meaning without relying on a color dot.
                Icon(painterResource(R.drawable.ic_chat_task), null, Modifier.size(15.dp), tint = foreground)
            }
            Text(
                uiStrings().get(R.string.chat_tool_capsule, title, uiStrings().get(state)),
                style = MaterialTheme.typography.labelMedium,
                maxLines = if (LocalDensity.current.fontScale > 1f) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (tokens.hyper) {
                Image(
                    imageVector = MiuixIcons.Basic.ArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(width = 8.dp, height = 13.dp),
                    colorFilter = ColorFilter.tint(foreground.copy(alpha = 0.7f)),
                )
            } else {
                Icon(painterResource(R.drawable.ic_settings_chevron), null, Modifier.size(14.dp), tint = foreground)
            }
        }
    }
    if (tokens.hyper) {
        val source = remember { MutableInteractionSource() }
        WithSafeSquircle {
            Box(
                Modifier
                    .hyperPressScale(true, source)
                    .squircleSurface(color = background, cornerRadius = tokens.statusCorner)
                    .clickable(role = Role.Button, interactionSource = source, indication = null, onClick = expand),
            ) {
                CompositionLocalProvider(LocalContentColor provides foreground) { rowContent() }
            }
        }
    } else {
        Surface(
            onClick = expand,
            shape = tokens.statusShape,
            color = background,
            contentColor = foreground,
            border = BorderStroke(0.6.dp, (if (failed) colors.error else colors.outlineVariant).copy(alpha = 0.45f)),
        ) { rowContent() }
    }
}
