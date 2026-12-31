package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.thetaStateColor
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import io.github.bytejuno.thetacore.ui.theme.ThetaMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

internal enum class SessionActivity(val label: Int) {
    RUNNING(R.string.drawer_running),
    DELEGATING(R.string.chat_background_delegation),
    MONITORING(R.string.drawer_monitoring),
    WAITING(R.string.drawer_waiting),
}

@Composable
private fun SessionActivityMark(activity: SessionActivity) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val mark = Modifier.size(8.dp)
    when (activity) {
        SessionActivity.RUNNING -> Box(mark.background(if (dark) Color(0xFF89B7FF) else Color(0xFF275DCE), CircleShape))
        SessionActivity.DELEGATING -> Canvas(mark) {
            val tint = if (dark) Color(0xFF89B7FF) else Color(0xFF275DCE)
            drawCircle(tint, 2.dp.toPx(), Offset(2.dp.toPx(), 6.dp.toPx()))
            drawCircle(tint, 2.dp.toPx(), Offset(6.dp.toPx(), 2.dp.toPx()))
        }
        SessionActivity.MONITORING -> Box(mark.border(2.dp, if (dark) Color(0xFF60D7A4) else Color(0xFF078354), CircleShape))
        SessionActivity.WAITING -> Canvas(Modifier.size(8.dp, 12.dp)) {
            val tint = if (dark) Color(0xFFFFBE61) else Color(0xFFA65A00)
            drawLine(tint, Offset(center.x, 1.5.dp.toPx()), center, 2.5.dp.toPx(), StrokeCap.Round)
            drawCircle(tint, 1.5.dp.toPx(), Offset(center.x, size.height - 1.5.dp.toPx()))
        }
    }
}

@Composable
internal fun ChatSessionRow(entry: SessionPreview, title: String, selected: Boolean, enabled: Boolean,
    actions: ChatUiActions, select: () -> Unit, delete: () -> Unit, groups: List<SessionGroup>,
    status: SessionActivity? = null,
    canExport: Boolean = enabled, canDelete: Boolean = enabled,
    selecting: Boolean, toggleSelection: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val titleColor = thetaStateColor(if (selected) colors.primary else colors.onSurface)
    val statusLabel = status?.let { uiStrings().get(it.label) }
    val source = remember { MutableInteractionSource() }
    val indication = if (tokens.hyper) null else ripple()
    val interaction = if (selecting) {
        Modifier.toggleable(value = selected, interactionSource = source, indication = indication, enabled = enabled,
            role = Role.Checkbox, onValueChange = { toggleSelection() })
    } else {
        Modifier.semantics { this.selected = selected }.combinedClickable(
            interactionSource = source, indication = indication, enabled = enabled,
            onLongClickLabel = uiStrings().get(R.string.drawer_select_multiple),
            onLongClick = toggleSelection, onClick = select,
        )
    }
    val content: @Composable RowScope.() -> Unit = {
        Row(
            Modifier.weight(1f).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (status != null) SessionActivityMark(status)
            Text(
                title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp, letterSpacing = 0.sp),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = titleColor,
            )
        }
        if (selecting) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            ThetaCheckbox(selected, onCheckedChange = null, enabled = enabled)
        } else ChatSessionMenu(entry, enabled, actions, groups, canExport = canExport, canDelete = canDelete,
            selectMultiple = toggleSelection, delete = delete)
    }
    val background = thetaStateColor(if (selected) colors.primary.copy(alpha = .105f) else Color.Transparent)
    val marker = animateDpAsState(if (selected && !selecting) 18.dp else 0.dp,
        tween(ThetaMotion.CONTROL, easing = ThetaMotion.easing(tokens.uiStyle)))
    val row: @Composable (Modifier) -> Unit = { surface ->
        Row(
            Modifier.fillMaxWidth().then(surface)
                .semantics { if (statusLabel != null) stateDescription = statusLabel }
                .then(interaction)
                .heightIn(min = 48.dp).padding(start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (marker.value > 0.dp) Box(Modifier.width(3.dp).height(marker.value).background(colors.primary, CircleShape))
            Spacer(Modifier.width(if (marker.value > 0.dp) 7.dp else 10.dp))
            content()
        }
    }
    if (tokens.hyper) WithSafeSquircle {
        row(Modifier.thetaPress(enabled, source).squircleSurface(color = background, cornerRadius = thetaCorner(Corner.TILE)))
    } else row(Modifier.thetaPress(enabled, source).clip(thetaShape(Corner.TILE)).background(background))
}
