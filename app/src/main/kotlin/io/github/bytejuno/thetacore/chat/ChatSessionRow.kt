package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun ChatSessionRow(entry: SessionPreview, title: String, selected: Boolean, enabled: Boolean,
    actions: ChatUiActions, select: () -> Unit, delete: () -> Unit, groups: List<SessionGroup>,
    showGroupName: Boolean, duplicateTitle: Boolean = false, status: String? = null,
    canExport: Boolean = enabled, canDelete: Boolean = enabled) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val groupName = if (showGroupName) groups.find { it.id == entry.groupId }?.name else null
    val subtitle = remember(entry, title, groupName, duplicateTitle, status) {
        sessionDisambiguationSubtitle(entry, title, groupName, duplicateTitle, status = status)
    }
    val titleLines = if (selected || duplicateTitle) 2 else 1
    if (tokens.hyper) {
        val selectedBg = colors.primaryContainer.copy(alpha = 0.65f)
        val source = remember { MutableInteractionSource() }
        WithSafeSquircle {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .hyperPressScale(enabled, source)
                    .squircleSurface(color = if (selected) selectedBg else Color.Transparent, cornerRadius = 14.dp)
                    .selectable(
                        selected = selected,
                        enabled = enabled,
                        interactionSource = source,
                        indication = null,
                        onClick = select,
                    )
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
                ChatSessionMenu(entry, enabled, actions, groups, canExport = canExport, canDelete = canDelete, delete = delete)
            }
        }
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .selectable(selected = selected, enabled = enabled, onClick = select)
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
        ChatSessionMenu(entry, enabled, actions, groups, canExport = canExport, canDelete = canDelete, delete = delete)
    }
}
