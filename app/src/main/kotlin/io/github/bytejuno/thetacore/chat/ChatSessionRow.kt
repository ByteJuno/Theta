package io.github.bytejuno.thetacore.chat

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
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

internal enum class SessionActivity(val label: Int) {
    RUNNING(R.string.drawer_running),
    MONITORING(R.string.drawer_monitoring),
    WAITING(R.string.drawer_waiting),
}

@Composable
private fun SessionActivityMark(activity: SessionActivity) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val mark = Modifier.size(8.dp)
    when (activity) {
        SessionActivity.RUNNING -> Box(mark.background(if (dark) Color(0xFF89B7FF) else Color(0xFF275DCE), CircleShape))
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
    showGroupName: Boolean, duplicateTitle: Boolean = false, status: SessionActivity? = null,
    canExport: Boolean = enabled, canDelete: Boolean = enabled,
    selecting: Boolean, toggleSelection: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val groupName = if (showGroupName) groups.find { it.id == entry.groupId }?.name else null
    val subtitle = remember(entry, title, groupName, duplicateTitle) {
        sessionDisambiguationSubtitle(entry, title, groupName, duplicateTitle)
    }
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
        Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (status != null) SessionActivityMark(status)
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp, letterSpacing = 0.sp),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = colors.onSurface)
            }
            if (subtitle != null) Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (selecting) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            ThetaCheckbox(selected, onCheckedChange = null, enabled = enabled)
        } else ChatSessionMenu(entry, enabled, actions, groups, canExport = canExport, canDelete = canDelete,
            selectMultiple = toggleSelection, delete = delete)
    }
    val background = if (selected) colors.surfaceContainerHigh else Color.Transparent
    val row: @Composable (Modifier) -> Unit = { surface ->
        Row(
            Modifier.fillMaxWidth().then(surface)
                .semantics { if (statusLabel != null) stateDescription = statusLabel }
                .then(interaction)
                .heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
    if (tokens.hyper) WithSafeSquircle {
        row(Modifier.hyperPressScale(enabled, source).squircleSurface(color = background, cornerRadius = thetaCorner(Corner.TILE)))
    } else row(Modifier.clip(thetaShape(Corner.TILE)).background(background))
}
