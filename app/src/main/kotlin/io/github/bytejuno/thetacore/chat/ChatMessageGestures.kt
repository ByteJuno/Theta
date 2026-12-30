package io.github.bytejuno.thetacore.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay

@Composable
internal fun MessageGestureTarget(
    index: Long,
    timeSelection: MutableState<Long?>,
    menu: Boolean,
    setMenu: (Boolean) -> Unit,
    menuContent: @Composable ColumnScope.() -> Unit,
    body: @Composable (Modifier) -> Unit,
) {
    val strings = uiStrings()
    val source = remember { MutableInteractionSource() }
    val hyper = LocalThetaThemeTokens.current.hyper
    val haptic = LocalHapticFeedback.current
    var anchor by remember(index) { mutableStateOf(IntOffset.Zero) }
    val showTime = timeSelection.value == index
    Box {
        // Observe the press without consuming it. Links, image previews and scrolling still win.
        body(Modifier.hyperPressScale(true, source).pointerInput(index) {
            awaitEachGesture { anchor = awaitFirstDown(requireUnconsumed = false).position.round() }
        }.combinedClickable(
            interactionSource = source, indication = if (hyper) null else ripple(),
            onClickLabel = strings.get(R.string.chat_controls_show_time),
            onLongClickLabel = strings.get(R.string.chat_message_actions),
            onClick = { timeSelection.value = if (showTime) null else index },
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                timeSelection.value = null
                setMenu(true)
            },
        ))
        if (menu) Box(Modifier.absoluteOffset { anchor }) {
            MessageActionPopup(
                expanded = true,
                onDismissRequest = { setMenu(false) },
                content = menuContent,
            )
        }
    }
}

@Composable
internal fun MessageSentTimeFooter(
    index: Long,
    sentAt: Long?,
    timeSelection: MutableState<Long?>,
    modifier: Modifier = Modifier,
) {
    val strings = uiStrings()
    val showTime = timeSelection.value == index
    if (showTime) {
        DisposableEffect(index) {
            onDispose { if (timeSelection.value == index) timeSelection.value = null }
        }
        LaunchedEffect(index) {
            delay(3000)
            if (timeSelection.value == index) timeSelection.value = null
        }
    }
    AnimatedVisibility(
        visible = showTime,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
    ) {
        Text(
            sentAt?.let(strings::dateTime) ?: strings.get(R.string.chat_controls_no_time),
            modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MessageActionPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!expanded) return
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val density = LocalDensity.current
    val marginPx = with(density) { 12.dp.roundToPx() }
    val gapPx = with(density) { 8.dp.roundToPx() }
    val topInset = WindowInsets.safeDrawing.getTop(density) + marginPx
    val positionProvider = remember(marginPx, gapPx, topInset) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
                val centeredX = anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2
                val x = centeredX.coerceIn(marginPx, maxX)
                val aboveY = anchorBounds.top - popupContentSize.height - gapPx
                val belowY = anchorBounds.bottom + gapPx
                val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
                val y = if (aboveY >= topInset) aboveY else belowY.coerceIn(marginPx, maxY)
                return IntOffset(x, y)
            }
        }
    }
    ThetaPageWindow {
        Popup(
            popupPositionProvider = positionProvider,
            onDismissRequest = onDismissRequest,
            properties = PopupProperties(focusable = true),
        ) {
            val shape = RoundedCornerShape(18.dp)
            val body: @Composable () -> Unit = {
                Column(
                    Modifier.widthIn(max = 304.dp).padding(horizontal = 6.dp, vertical = 6.dp),
                    content = content,
                )
            }
            if (tokens.hyper) {
                val popupColors = thetaPopupSurfaceColors(colors, isDark)
                WithSafeSquircle {
                    Surface(
                        shape = shape,
                        color = popupColors.container,
                        tonalElevation = 0.dp,
                        shadowElevation = if (isDark) 12.dp else 10.dp,
                        border = BorderStroke(0.6.dp, popupColors.border),
                        content = body,
                    )
                }
            } else {
                Surface(
                    shape = shape,
                    color = colors.surfaceContainerHigh,
                    tonalElevation = 2.dp,
                    shadowElevation = 6.dp,
                    border = BorderStroke(0.6.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                    content = body,
                )
            }
        }
    }
}

@Composable
internal fun MessageMenuAction(
    label: String,
    icon: Painter,
    enabled: Boolean = true,
    iconTint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val hyper = LocalThetaThemeTokens.current.hyper
    val source = remember { MutableInteractionSource() }
    val contentColor = if (enabled) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .hyperPressScale(enabled, source)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = source,
                indication = if (hyper) null else ripple(),
                onClick = onClick,
            )
            .sizeIn(minWidth = 54.dp, minHeight = 46.dp)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            painter = icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = if (enabled) iconTint else contentColor,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            color = contentColor,
        )
    }
}
