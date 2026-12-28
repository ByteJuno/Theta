package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*

@Composable
internal fun Md3RadioRow(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth()
            .then(if (selected && enabled) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = .07f)) else Modifier)
            .heightIn(min = 54.dp)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                interactionSource = source,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = when {
                    !enabled -> colors.disabledContentColor
                    else -> colors.onSurface
                },
            )
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (enabled) colors.onSurfaceVariant else colors.disabledContentColor)
            }
        }
    }
}

@Composable
internal fun Md3SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
    switchModifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 58.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = source,
                indication = LocalIndication.current,
                onValueChange = withToggleFeedback(onCheckedChange),
            )
            .then(switchModifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                color = if (enabled) colors.onSurface else colors.disabledContentColor)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (enabled) colors.onSurfaceVariant else colors.disabledContentColor)
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun Md3Link(
    title: String,
    summary: String?,
    icon: Int? = null,
    enabled: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth().clickable(
            interactionSource = source, indication = LocalIndication.current,
            enabled = enabled, role = Role.Button, onClick = onClick,
        )
            .heightIn(min = 58.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingContent != null) {
            Box(if (enabled) Modifier else Modifier.alpha(0.45f)) { leadingContent() }
        } else if (icon != null) {
            Surface(
                shape = CircleShape,
                color = if (enabled) colors.primaryContainer else colors.surfaceContainerHigh,
                contentColor = if (enabled) colors.onPrimaryContainer else colors.disabledContentColor,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painterResource(icon),
                        null,
                        Modifier.size(19.dp),
                        tint = if (enabled) colors.onPrimaryContainer else colors.disabledContentColor,
                    )
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                color = if (enabled) colors.onSurface else colors.disabledContentColor)
            if (summary != null) Text(
                summary,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) colors.onSurfaceVariant else colors.disabledContentColor,
            )
        }
        if (trailingContent != null) {
            trailingContent()
        } else {
            ThetaRowArrow(enabled = enabled)
        }
    }
}

/** Outer ends carry the card corner, inner joints a small one, so a group reads as a single cut block. */
internal fun md3SettingsItemShape(index: Int, size: Int, scale: Float = 1f): RoundedCornerShape {
    val outer = Corner.CARD.size(UiStyle.MATERIAL3, scale)
    val joint = Corner.MICRO.size(UiStyle.MATERIAL3, scale)
    val top = if (index == 0) outer else joint
    val bottom = if (index == size - 1) outer else joint
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable
internal fun Md3ItemGroup(size: Int, item: @Composable (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val container = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(size) { index ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = md3SettingsItemShape(index, size, tokens.cornerScale),
                color = container,
                contentColor = contentColorFor(container),
            ) { item(index) }
        }
    }
}

@Composable
internal fun Md3SettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val container = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = thetaShape(Corner.CARD),
        color = container,
        contentColor = contentColorFor(container),
    ) { Column(content = content) }
}

@Composable
internal fun Md3EmptyStateCard(
    icon: Int,
    title: String,
    message: String?,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Md3SettingsCard {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = colors.primaryContainer,
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(icon), null, Modifier.size(24.dp), tint = colors.onPrimaryContainer)
                }
            }
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (message != null) Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (actionLabel != null && onAction != null) {
                ThetaTonalButton(
                    onClick = onAction,
                    enabled = actionEnabled,
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
internal fun Md3SectionTitle(text: String) {
    Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun Md3HintText(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Md3CardDivider(insetStart: Dp, insetEnd: Dp = if (insetStart == 0.dp) 0.dp else 16.dp) {
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(Modifier.padding(start = insetStart, end = insetEnd), thickness = .5.dp,
        color = colors.outlineVariant.copy(alpha = if (colors.surface.luminance() < .5f) .35f else .4f))
}

@Composable
internal fun Md3StatusBadge(label: String, positive: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = thetaShape(Corner.TAG),
        color = if (positive) colors.primaryContainer.copy(alpha = .45f) else colors.surfaceContainerHigh,
        contentColor = if (positive) colors.onPrimaryContainer else colors.onSurfaceVariant) {
        Text(label, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}
