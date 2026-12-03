package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*

@Composable
internal fun SettingsSectionTitle(text: String) {
    Text(
        text,
        modifier = Modifier.padding(start = 6.dp, top = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val container = if (tokens.hyper && !isDark) colors.surfaceContainerLowest else colors.surfaceContainerLow
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = tokens.cardShape,
        color = container,
        contentColor = if (tokens.hyper) colors.onSurface else contentColorFor(container),
    ) {
        Column(content = content)
    }
}

@Composable
internal fun SettingsItemGroup(size: Int, item: @Composable (Int) -> Unit) {
    if (size == 0) return
    if (LocalThetaThemeTokens.current.hyper) {
        SettingsCard {
            repeat(size) { index ->
                if (index > 0) SettingsCardDivider()
                item(index)
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(size) { index ->
                val top = if (index == 0) 20.dp else 6.dp
                val bottom = if (index == size - 1) 20.dp else 6.dp
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(top, top, bottom, bottom),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { item(index) }
            }
        }
    }
}

@Composable
internal fun SettingsHintText(text: String) {
    Text(text, Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SettingsCardDivider(insetStart: Dp = LocalThetaThemeTokens.current.pageInset) {
    val tokens = LocalThetaThemeTokens.current
    HorizontalDivider(
        Modifier.padding(start = insetStart, end = tokens.pageInset),
        thickness = .5.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Composable
internal fun SettingsRadioRow(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 54.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = tokens.pageInset, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ThetaChoiceIndicator(selected, enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (enabled) colors.onSurface else colors.disabledContentColor)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (enabled) colors.onSurfaceVariant else colors.disabledContentColor)
            }
        }
    }
}

@Composable
internal fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
    switchModifier: Modifier = Modifier,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 58.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = tokens.pageInset, vertical = 12.dp),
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
        ThetaSwitch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = switchModifier)
    }
}

@Composable
internal fun SettingsStatusBadge(label: String, positive: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (positive) colors.primaryContainer.copy(alpha = .45f) else colors.surfaceContainerHigh,
        contentColor = if (positive) colors.onPrimaryContainer else colors.onSurfaceVariant,
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
internal fun SettingsEmptyStateCard(
    icon: Int,
    title: String,
    message: String,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    SettingsCard {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.primaryContainer.copy(alpha = 0.55f),
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(icon), null, Modifier.size(24.dp), tint = colors.primary)
                }
            }
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (actionLabel != null && onAction != null) {
                FilledTonalButton(
                    onClick = onAction,
                    enabled = actionEnabled,
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(disabledContentColor = colors.disabledContentColor),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
internal fun SettingsLink(
    title: String,
    summary: String?,
    icon: Int? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().hyperPressScale(enabled, source).clickable(
            interactionSource = source, indication = if (tokens.hyper) null else LocalIndication.current,
            enabled = enabled, onClick = onClick,
        )
            .heightIn(min = 58.dp).padding(horizontal = tokens.pageInset, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Surface(
                shape = RoundedCornerShape(if (tokens.hyper) 12.dp else 10.dp),
                color = colors.primaryContainer.copy(alpha = 0.32f),
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(icon), null, Modifier.size(19.dp), tint = colors.primary)
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                color = if (enabled) colors.onSurface else colors.disabledContentColor)
            if (summary != null) Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) colors.onSurfaceVariant else colors.disabledContentColor,
            )
        }
        if (enabled) Icon(
            painterResource(R.drawable.ic_settings_chevron),
            null,
            Modifier.size(16.dp),
            tint = colors.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}
