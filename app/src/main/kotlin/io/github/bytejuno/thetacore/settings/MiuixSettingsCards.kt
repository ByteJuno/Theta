package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaInGlassOverlay
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaLeadingIcon
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaStatusPositiveColors
import io.github.bytejuno.thetacore.ui.theme.withToggleFeedback
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentColors
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider as MiuixHorizontalDivider
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonLocation
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreferenceDefaults
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun MiuixSettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < .5f
    val inGlassOverlay = LocalThetaInGlassOverlay.current
    val radius = thetaCorner(Corner.CARD)
    val cardBg = when {
        inGlassOverlay -> if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLow
        isDark -> colors.surfaceContainerLow
        else -> colors.surfaceContainerLowest
    }
    WithSafeSquircle {
        Card(
            modifier = modifier.fillMaxWidth(),
            cornerRadius = radius,
            colors = CardDefaults.defaultColors(
                color = cardBg,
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
        // Contiguous preferences share a surface. Form sections can still request a divider.
        repeat(size) { index -> item(index) }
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
    val rowModifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {
        role = Role.Button
        if (!enabled) disabled()
    }
    val startAction: (@Composable () -> Unit)? = if (leadingContent != null) {
        {
            Box(Modifier.padding(end = 4.dp).then(if (enabled) Modifier else Modifier.alpha(0.45f))) {
                leadingContent()
            }
        }
    } else icon?.let { resource ->
        {
            ThetaLeadingIcon(
                resource,
                Modifier.padding(end = 4.dp),
                tint = iconTint ?: colors.onSurfaceVariant,
                enabled = enabled,
            )
        }
    }
    WithSafeSquircle {
        val titleColor = BasicComponentColors(colors.onSurface, colors.disabledContentColor)
        val summaryColor = BasicComponentColors(colors.onSurfaceVariant, colors.disabledContentColor)
        if (trailingContent == null) {
            ArrowPreference(
                modifier = rowModifier,
                title = title,
                titleColor = titleColor,
                summary = summary,
                summaryColor = summaryColor,
                startAction = startAction,
                onClick = onClick,
                enabled = enabled,
            )
        } else {
            BasicComponent(
                modifier = rowModifier,
                title = title,
                summary = summary,
                titleColor = titleColor,
                summaryColor = summaryColor,
                enabled = enabled,
                onClick = onClick,
                role = Role.Button,
                startAction = startAction,
                endActions = { trailingContent() },
            )
        }
    }
}

@Composable
internal fun MiuixSwitchRow(
    title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit,
    subtitle: String?, enabled: Boolean, switchModifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val toggle = withToggleFeedback(onCheckedChange)
    WithSafeSquircle {
        Box(Modifier.then(switchModifier).fillMaxWidth()) {
            SwitchPreference(
                checked = checked,
                onCheckedChange = toggle,
                title = title,
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
                    role = Role.Switch
                    this[SemanticsProperties.Text] = listOfNotNull(
                        androidx.compose.ui.text.AnnotatedString(title),
                        subtitle?.let { androidx.compose.ui.text.AnnotatedString(it) },
                    )
                    this.toggleableState = ToggleableState(checked)
                    if (!enabled) disabled()
                    this.onClick(label = title) {
                        if (enabled) {
                            toggle(!checked)
                            true
                        } else false
                    }
                },
                titleColor = BasicComponentColors(colors.onSurface, colors.disabledContentColor),
                summary = subtitle,
                summaryColor = BasicComponentColors(colors.onSurfaceVariant, colors.disabledContentColor),
                enabled = enabled,
            )
        }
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
        RadioButtonPreference(
            title = label,
            selected = selected,
            onClick = onClick,
            modifier = Modifier.fillMaxWidth()
                .clearAndSetSemantics {
                    role = Role.RadioButton
                    this[SemanticsProperties.Text] = listOfNotNull(
                        androidx.compose.ui.text.AnnotatedString(label),
                        subtitle?.let { androidx.compose.ui.text.AnnotatedString(it) },
                    )
                    this.selected = selected
                    if (!enabled) disabled()
                    this.onClick(label = label) {
                        if (enabled) {
                            onClick()
                            true
                        } else false
                    }
                }.then(modifier),
            summary = subtitle,
            colors = RadioButtonPreferenceDefaults.radioButtonPreferenceColors(
                titleColor = BasicComponentColors(colors.onSurface, colors.disabledContentColor),
                selectedTitleColor = BasicComponentColors(colors.primary, colors.disabledContentColor),
                summaryColor = BasicComponentColors(colors.onSurfaceVariant, colors.disabledContentColor),
                selectedSummaryColor = BasicComponentColors(colors.onSurfaceVariant, colors.disabledContentColor),
            ),
            radioButtonLocation = RadioButtonLocation.End,
            enabled = enabled,
        )
    }
}

@Composable
internal fun MiuixSectionTitle(text: String) {
    Text(text, Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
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
