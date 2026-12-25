package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun ChatSessionRow(entry: SessionPreview, title: String, selected: Boolean, enabled: Boolean,
    actions: ChatUiActions, select: () -> Unit, delete: () -> Unit, groups: List<SessionGroup>,
    showGroupName: Boolean, duplicateTitle: Boolean = false, status: String? = null,
    canExport: Boolean = enabled, canDelete: Boolean = enabled,
    selecting: Boolean, toggleSelection: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val groupName = if (showGroupName) groups.find { it.id == entry.groupId }?.name else null
    val subtitle = remember(entry, title, groupName, duplicateTitle, status) {
        sessionDisambiguationSubtitle(entry, title, groupName, duplicateTitle, status = status)
    }
    val titleLines = if (selected || duplicateTitle) 2 else 1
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
    val trailing: @Composable () -> Unit = {
        if (selecting) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            ThetaCheckbox(selected, onCheckedChange = null, enabled = enabled)
        } else ChatSessionMenu(entry, enabled, actions, groups, canExport = canExport, canDelete = canDelete,
            selectMultiple = toggleSelection, delete = delete)
    }
    if (tokens.hyper) {
        val isDark = colors.surface.luminance() < 0.5f
        val rowCorner = thetaCorner(Corner.TILE)
        val selectedBg = if (isDark) colors.primaryContainer.copy(alpha = 0.65f) else colors.surfaceContainerLowest
        val borderMod = if (selected && !isDark) {
            Modifier.squircleBorder(0.5.dp, colors.primary.copy(alpha = 0.22f), cornerRadius = rowCorner)
        } else Modifier
        WithSafeSquircle {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .hyperPressScale(enabled, source)
                    .squircleSurface(color = if (selected) selectedBg else Color.Transparent, cornerRadius = rowCorner)
                    .then(borderMod)
                    .then(interaction)
                    .heightIn(min = 54.dp)
                    .padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        title,
                        maxLines = titleLines,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) colors.primary else colors.onSurface,
                    )
                    if (subtitle != null) {
                        Text(
                            subtitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (status != null) colors.primary else colors.onSurfaceVariant,
                        )
                    }
                }
                trailing()
            }
        }
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth().clip(thetaShape(Corner.TILE))
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .then(interaction)
            .heightIn(min = 52.dp).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, maxLines = titleLines, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
            if (subtitle != null) {
                Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall, color = if (status != null) colors.primary else colors.onSurfaceVariant)
            }
        }
        trailing()
    }
}
