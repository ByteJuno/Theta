package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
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
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth()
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
                onValueChange = onCheckedChange,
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
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().clickable(
            interactionSource = source, indication = LocalIndication.current,
            enabled = enabled, onClick = onClick,
        )
            .heightIn(min = 58.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingContent != null) {
            Box(if (enabled) Modifier else Modifier.alpha(0.45f)) { leadingContent() }
        } else if (icon != null) {
            val isDark = colors.surface.luminance() < 0.5f
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.primaryContainer.copy(alpha = if (!enabled) 0.12f else if (isDark) 0.38f else 0.58f),
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painterResource(icon),
                        null,
                        Modifier.size(19.dp),
                        tint = if (!enabled) colors.disabledContentColor else if (isDark) colors.primary else colors.onPrimaryContainer,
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
        Icon(
            painterResource(R.drawable.ic_settings_chevron),
            null,
            Modifier.size(16.dp),
            tint = if (enabled) colors.onSurfaceVariant.copy(alpha = 0.7f) else colors.disabledContentColor,
        )
    }
}

internal fun md3SettingsItemShape(index: Int, size: Int): RoundedCornerShape = RoundedCornerShape(
    topStart = if (index == 0) 20.dp else 4.dp,
    topEnd = if (index == 0) 20.dp else 4.dp,
    bottomStart = if (index == size - 1) 20.dp else 4.dp,
    bottomEnd = if (index == size - 1) 20.dp else 4.dp,
)

@Composable
internal fun Md3ItemGroup(size: Int, item: @Composable (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val container = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(size) { index ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = md3SettingsItemShape(index, size),
                color = container,
                contentColor = contentColorFor(container),
                border = BorderStroke(0.6.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.34f else 0.44f)),
            ) { item(index) }
        }
    }
}

@Composable
internal fun Md3SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val container = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = container,
        contentColor = contentColorFor(container),
        border = BorderStroke(0.6.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.34f else 0.44f)),
    ) { Column(content = content) }
}

@Composable
internal fun Md3EmptyStateCard(
    icon: Int,
    title: String,
    message: String,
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
                shape = RoundedCornerShape(14.dp),
                color = colors.primaryContainer,
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(icon), null, Modifier.size(24.dp), tint = colors.onPrimaryContainer)
                }
            }
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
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
    Text(text, Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp),
        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun Md3HintText(text: String) {
    Text(text, Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Md3CardDivider(insetStart: Dp, insetEnd: Dp = if (insetStart == 0.dp) 0.dp else 16.dp) {
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(Modifier.padding(start = insetStart, end = insetEnd), thickness = .5.dp,
        color = colors.outlineVariant.copy(alpha = if (colors.surface.luminance() < .5f) .45f else .5f))
}

@Composable
internal fun Md3StatusBadge(label: String, positive: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(6.dp),
        color = if (positive) colors.primaryContainer.copy(alpha = .45f) else colors.surfaceContainerHigh,
        contentColor = if (positive) colors.onPrimaryContainer else colors.onSurfaceVariant) {
        Text(label, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}
