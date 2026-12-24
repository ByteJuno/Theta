package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixHorizontalDivider
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentColors
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight

@Composable
internal fun MiuixSettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    WithSafeSquircle {
        Card(
            modifier = modifier.fillMaxWidth(),
            cornerRadius = 16.dp,
            colors = CardDefaults.defaultColors(
                color = if (colors.surface.luminance() < .5f) colors.surfaceContainerLow else colors.surfaceContainerLowest,
                contentColor = colors.onSurface,
            ),
            content = {
                // Miuix and Material use distinct content color locals.
                CompositionLocalProvider(LocalContentColor provides colors.onSurface) { content() }
            },
        )
    }
}

@Composable
internal fun MiuixItemGroup(size: Int, item: @Composable (Int) -> Unit) {
    MiuixSettingsCard {
        repeat(size) { index ->
            if (index > 0) MiuixCardDivider()
            item(index)
        }
    }
}

@Composable
internal fun MiuixLink(
    title: String, summary: String?, icon: Int?, enabled: Boolean,
    leadingContent: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < .5f
    WithSafeSquircle {
        BasicComponent(
            modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                role = Role.Button
                if (!enabled) disabled()
            },
            title = title,
            summary = summary,
            titleColor = BasicComponentColors(colors.onSurface, colors.disabledContentColor),
            summaryColor = BasicComponentColors(colors.onSurfaceVariant, colors.disabledContentColor),
            enabled = enabled,
            onClick = onClick,
            role = Role.Button,
            startAction = if (leadingContent != null) {
                { Box(if (enabled) Modifier else Modifier.alpha(0.45f)) { leadingContent() } }
            } else icon?.let { resource ->
                {
                    WithSafeSquircle {
                        Box(
                            Modifier.size(32.dp).squircleSurface(
                                color = if (enabled) colors.primaryContainer.copy(alpha = if (isDark) 0.52f else 0.68f)
                                else colors.surfaceContainerHigh,
                                cornerRadius = 10.dp,
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(resource), null, Modifier.size(18.dp),
                                tint = if (enabled) colors.primary else colors.disabledContentColor,
                            )
                        }
                    }
                }
            },
            endActions = {
                if (trailingContent != null) {
                    trailingContent()
                } else {
                    Icon(
                        MiuixIcons.Basic.ArrowRight, null, Modifier.size(18.dp),
                        tint = if (enabled) colors.onSurfaceVariant.copy(alpha = 0.65f) else colors.disabledContentColor,
                    )
                }
            },
        )
    }
}

/** BasicComponent is the native preference row, with one accessible toggle owner.
 * switchModifier belongs to that interactive owner so tags remain visible in merged semantics.
 * The endActions switch is decorative.
 */
@Composable
internal fun MiuixSwitchRow(
    title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit,
    subtitle: String?, enabled: Boolean, switchModifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    WithSafeSquircle {
        BasicComponent(
            modifier = Modifier.then(switchModifier).fillMaxWidth().semantics(mergeDescendants = true) {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
                if (!enabled) disabled()
            },
            title = title,
            summary = subtitle,
            titleColor = BasicComponentColors(colors.onSurface, colors.disabledContentColor),
            summaryColor = BasicComponentColors(colors.onSurfaceVariant, colors.disabledContentColor),
            enabled = enabled,
            onClick = {
                val next = !checked
                haptic.performHapticFeedback(if (next) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                onCheckedChange(next)
            },
            role = Role.Switch,
            endActions = {
                ThetaSwitch(checked, onCheckedChange = null, enabled = enabled)
            },
        )
    }
}

@Composable
internal fun MiuixRadioRow(
    label: String, selected: Boolean, enabled: Boolean, subtitle: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    WithSafeSquircle {
        BasicComponent(
            modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                role = Role.RadioButton
                this.selected = selected
                if (!enabled) disabled()
            },
            title = label,
            summary = subtitle,
            titleColor = BasicComponentColors(
                if (selected) colors.primary else colors.onSurface,
                colors.disabledContentColor,
            ),
            summaryColor = BasicComponentColors(colors.onSurfaceVariant, colors.disabledContentColor),
            enabled = enabled,
            onClick = onClick,
            role = Role.RadioButton,
            startAction = { ThetaChoiceIndicator(selected, enabled) },
        )
    }
}

@Composable
internal fun MiuixEmptyStateCard(
    icon: Int,
    title: String,
    message: String,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    MiuixSettingsCard {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WithSafeSquircle {
                Box(
                    Modifier.size(48.dp).squircleSurface(color = colors.primaryContainer, cornerRadius = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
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
internal fun MiuixSectionTitle(text: String) {
    MiuixSmallTitle(text = text, textColor = MaterialTheme.colorScheme.onSurfaceVariant,
        insideMargin = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 0.dp))
}

@Composable
internal fun MiuixHintText(text: String) {
    Text(text, Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun MiuixCardDivider(
    insetStart: Dp = LocalThetaThemeTokens.current.pageInset,
    insetEnd: Dp = if (insetStart == 0.dp) 0.dp else 16.dp,
) {
    val colors = MaterialTheme.colorScheme
    MiuixHorizontalDivider(modifier = Modifier.padding(start = insetStart, end = insetEnd), thickness = .5.dp,
        color = colors.outlineVariant.copy(alpha = if (colors.surface.luminance() < .5f) .18f else .14f))
}

@Composable
internal fun MiuixStatusBadge(label: String, positive: Boolean) {
    val colors = MaterialTheme.colorScheme
    WithSafeSquircle {
        Box(Modifier.squircleSurface(
            color = if (positive) colors.primaryContainer.copy(alpha = .72f) else colors.surfaceContainerHigh,
            cornerRadius = 8.dp).padding(horizontal = 10.dp, vertical = 4.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall,
                color = if (positive) colors.onPrimaryContainer else colors.onSurfaceVariant)
        }
    }
}
