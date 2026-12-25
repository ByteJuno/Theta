package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaRowArrow
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixHorizontalDivider
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.thetaStatusPositiveColors
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentColors
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon

@Composable
internal fun MiuixSettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < .5f
    val radius = thetaCorner(Corner.CARD)
    WithSafeSquircle {
        Card(
            modifier = modifier.fillMaxWidth().then(
                if (isDark) Modifier.squircleBorder(0.5.dp, Color.White.copy(alpha = 0.06f), cornerRadius = radius)
                else Modifier,
            ),
            cornerRadius = radius,
            colors = CardDefaults.defaultColors(
                color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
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
    iconTint: Color? = null,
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
                    val accent = iconTint ?: colors.primary
                    WithSafeSquircle {
                        Box(
                            Modifier.padding(end = 6.dp).size(32.dp).squircleSurface(
                                color = if (enabled) accent.copy(alpha = if (isDark) 0.20f else 0.13f) else colors.surfaceContainerHigh,
                                cornerRadius = thetaCorner(Corner.TAG),
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(resource), null, Modifier.size(20.dp),
                                tint = if (enabled) accent else colors.disabledContentColor,
                            )
                        }
                    }
                }
            },
            endActions = {
                if (trailingContent != null) {
                    trailingContent()
                } else {
                    ThetaRowArrow(enabled = enabled)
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
            modifier = modifier.fillMaxWidth()
                .then(if (selected && enabled) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = .07f)) else Modifier)
                .semantics(mergeDescendants = true) {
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
            endActions = { ThetaChoiceIndicator(selected, enabled) },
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
    Column(
        Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 440.dp).padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WithSafeSquircle {
            Box(
                Modifier.size(48.dp).squircleSurface(color = colors.primary.copy(alpha = .10f), cornerRadius = thetaCorner(Corner.TILE)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(icon), null, Modifier.size(24.dp), tint = colors.primary)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(10.dp))
            ThetaTonalButton(
                onClick = onAction,
                enabled = actionEnabled,
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
internal fun MiuixSectionTitle(text: String) {
    MiuixSmallTitle(text = text, textColor = MaterialTheme.colorScheme.primary,
        insideMargin = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 0.dp))
}

@Composable
internal fun MiuixHintText(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun MiuixCardDivider(
    insetStart: Dp = LocalThetaThemeTokens.current.pageInset,
    insetEnd: Dp = if (insetStart == 0.dp) 0.dp else 16.dp,
) {
    val colors = MaterialTheme.colorScheme
    MiuixHorizontalDivider(modifier = Modifier.padding(start = insetStart, end = insetEnd), thickness = .5.dp,
        color = colors.outlineVariant.copy(alpha = if (colors.surface.luminance() < .5f) .22f else .16f))
}

@Composable
internal fun MiuixStatusBadge(label: String, positive: Boolean) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < .5f
    val (bg, fg) = if (positive) thetaStatusPositiveColors(isDark)
        else colors.surfaceContainerHigh to colors.onSurfaceVariant
    WithSafeSquircle {
        Box(Modifier.squircleSurface(color = bg, cornerRadius = thetaCorner(Corner.TAG)).padding(horizontal = 8.dp, vertical = 3.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, color = fg)
        }
    }
}
