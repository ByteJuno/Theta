package io.github.bytejuno.thetacore.settings

import io.github.bytejuno.thetacore.ui.theme.ThetaMotion
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

internal fun choiceColumns(width: Dp, minimum: Dp, scale: Float, count: Int): Int {
    if (count <= 0) return 0
    val capacity = ((width + 8.dp) / (minimum * scale.coerceAtLeast(1f) + 8.dp)).toInt()
    val columns = capacity.coerceIn(1, minOf(4, count))
    val rows = (count + columns - 1) / columns
    return (count + rows - 1) / rows
}

/** Short, comparable options. Keep descriptive and security-sensitive options in full rows. */
@Composable
internal fun <T> SettingsChoiceTiles(
    choices: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean,
    minimum: Dp = 80.dp,
    available: (T) -> Boolean = { true },
    preview: (@Composable (T, Color) -> Unit)? = null,
    onSelect: (T) -> Unit,
) {
    if (choices.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val hyper = LocalThetaThemeTokens.current.hyper
    val haptic = LocalHapticFeedback.current
    val corner = thetaCorner(Corner.TILE)
    val shape = thetaShape(Corner.TILE)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(12.dp).selectableGroup()) {
        val columns = choiceColumns(maxWidth, minimum, LocalDensity.current.fontScale, choices.size)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (value, label) ->
                        val active = selected == value
                        val interactive = enabled && available(value)
                        val ink by animateColorAsState(
                            when {
                                !interactive -> colors.disabledContentColor
                                active -> colors.primary
                                else -> colors.onSurface
                            },
                            tween(ThetaMotion.CONTROL, easing = ThetaMotion.easing(LocalThetaThemeTokens.current.uiStyle)),
                        )
                        val bg by animateColorAsState(
                            if (active) colors.primary.copy(alpha = .105f) else colors.onSurface.copy(alpha = .055f),
                            tween(ThetaMotion.CONTROL, easing = ThetaMotion.easing(LocalThetaThemeTokens.current.uiStyle)),
                        )
                        val border by animateColorAsState(
                            if (active) colors.primary.copy(alpha = .45f) else Color.Transparent,
                            tween(ThetaMotion.CONTROL, easing = ThetaMotion.easing(LocalThetaThemeTokens.current.uiStyle)),
                        )
                        val source = remember { MutableInteractionSource() }
                        val tileContent: @Composable ColumnScope.() -> Unit = {
                            preview?.invoke(value, ink)
                            Text(label, style = MaterialTheme.typography.labelLarge, color = ink,
                                textAlign = TextAlign.Center, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                        }
                        if (hyper) {
                            WithSafeSquircle {
                                Column(
                                    Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                                        .thetaPress(interactive, source)
                                        .squircleSurface(color = bg, cornerRadius = corner)
                                        .squircleBorder(if (active) 1.dp else 0.dp, border, cornerRadius = corner)
                                        .selectable(
                                            selected = active,
                                            enabled = interactive,
                                            role = Role.RadioButton,
                                            interactionSource = source,
                                            indication = null,
                                        ) {
                                            if (!active) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onSelect(value)
                                        }
                                        .padding(horizontal = 6.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                                    content = tileContent,
                                )
                            }
                        } else {
                            Column(
                                Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).clip(shape)
                                    .background(bg)
                                    .then(if (active) Modifier.border(1.dp, border, shape) else Modifier)
                                    .selectable(
                                        selected = active,
                                        enabled = interactive,
                                        role = Role.RadioButton,
                                        interactionSource = source,
                                        indication = LocalIndication.current,
                                    ) { onSelect(value) }
                                    .padding(horizontal = 6.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                                content = tileContent,
                            )
                        }
                    }
                }
            }
        }
    }
}
