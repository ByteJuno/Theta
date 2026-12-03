package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixHorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun SettingsSectionTitle(text: String) {
    val tokens = LocalThetaThemeTokens.current
    if (tokens.hyper) {
        MiuixSmallTitle(
            text = text,
            textColor = MaterialTheme.colorScheme.onSurfaceVariant,
            insideMargin = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 0.dp),
        )
        return
    }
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
    if (tokens.hyper) {
        val container = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
        CompositionLocalProvider(LocalSquircleEnabled provides (LocalSquircleEnabled.current && squircleShaderSupported)) {
            MiuixCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = tokens.cardCorner,
                colors = MiuixCardDefaults.defaultColors(
                    color = container,
                    contentColor = colors.onSurface,
                ),
            ) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                    content()
                }
            }
        }
        return
    }
    val container = colors.surfaceContainerLow
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = tokens.cardShape,
        color = container,
        contentColor = contentColorFor(container),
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
    val tokens = LocalThetaThemeTokens.current
    Text(
        text,
        Modifier.padding(horizontal = if (tokens.hyper) 14.dp else 6.dp, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SettingsCardDivider(insetStart: Dp = LocalThetaThemeTokens.current.pageInset) {
    val tokens = LocalThetaThemeTokens.current
    if (tokens.hyper) {
        MiuixHorizontalDivider(
            modifier = Modifier.padding(start = insetStart, end = tokens.pageInset),
            thickness = 0.75.dp,
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        return
    }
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
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = if (tokens.hyper) 56.dp else 54.dp)
            .hyperPressScale(enabled, source)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                interactionSource = source,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = tokens.pageInset, vertical = if (tokens.hyper) 12.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!tokens.hyper) {
            ThetaChoiceIndicator(selected, enabled)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected || tokens.hyper) FontWeight.Medium else FontWeight.Normal,
                color = when {
                    !enabled -> colors.disabledContentColor
                    tokens.hyper && selected -> colors.primary
                    else -> colors.onSurface
                },
            )
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (enabled) colors.onSurfaceVariant else colors.disabledContentColor)
            }
        }
        if (tokens.hyper) {
            ThetaChoiceIndicator(selected, enabled)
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
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 58.dp)
            .hyperPressScale(enabled, source)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = source,
                indication = LocalIndication.current,
                onValueChange = onCheckedChange,
            )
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
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val bg = if (positive) colors.primaryContainer.copy(alpha = if (tokens.hyper) 0.72f else 0.45f) else colors.surfaceContainerHigh
    val fg = if (positive) colors.onPrimaryContainer else colors.onSurfaceVariant
    if (tokens.hyper) {
        Box(
            Modifier.squircleSurface(color = bg, cornerRadius = 8.dp)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = fg)
        }
        return
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg,
        contentColor = fg,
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
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    SettingsCard {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (tokens.hyper) {
                Box(
                    Modifier.size(48.dp).squircleSurface(color = colors.primaryContainer.copy(alpha = 0.7f), cornerRadius = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(icon), null, Modifier.size(24.dp), tint = colors.primary)
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = colors.primary)
                    }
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
            interactionSource = source, indication = LocalIndication.current,
            enabled = enabled, onClick = onClick,
        )
            .heightIn(min = if (tokens.hyper) 60.dp else 58.dp)
            .padding(horizontal = tokens.pageInset, vertical = if (tokens.hyper) 12.dp else 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            if (tokens.hyper) {
                Box(
                    Modifier.size(38.dp).squircleSurface(color = colors.primary.copy(alpha = 0.12f), cornerRadius = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(icon), null, Modifier.size(20.dp), tint = colors.primary)
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.primaryContainer.copy(alpha = 0.32f),
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(painterResource(icon), null, Modifier.size(19.dp), tint = colors.primary)
                    }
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
        if (enabled) {
            if (tokens.hyper) {
                Image(
                    imageVector = MiuixIcons.Basic.ArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(width = 10.dp, height = 16.dp),
                    colorFilter = ColorFilter.tint(colors.onSurfaceVariant.copy(alpha = 0.55f)),
                )
            } else {
                Icon(
                    painterResource(R.drawable.ic_settings_chevron),
                    null,
                    Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        }
    }
}
