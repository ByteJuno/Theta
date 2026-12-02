package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun Modifier.hyperPressScale(enabled: Boolean, source: InteractionSource): Modifier {
    if (!LocalThetaThemeTokens.current.hyper || !enabled) return this
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val amount = animateFloatAsState(if (pressed) 1f else 0f, spring(dampingRatio = Spring.DampingRatioNoBouncy))
    val ink = MaterialTheme.colorScheme.onSurface
    return graphicsLayer { scaleX = 1f - .03f * amount.value; scaleY = scaleX }.drawWithContent {
        drawContent()
        drawRect(ink.copy(alpha = if (focused) .12f else .06f * amount.value))
    }
}

/** With a null callback the parent settings row owns the action and switch semantics. */
@Composable
internal fun ThetaSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?,
    enabled: Boolean = true, modifier: Modifier = Modifier) {
    if (!LocalThetaThemeTokens.current.hyper) {
        Switch(checked, onCheckedChange, modifier = modifier, enabled = enabled)
        return
    }
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val progress = animateFloatAsState(if (checked) 1f else 0f, spring(dampingRatio = Spring.DampingRatioNoBouncy))
    val action = if (onCheckedChange == null) Modifier else Modifier.toggleable(checked, source, indication = null,
        enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
    Box(modifier.then(action).sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(48.dp, 28.dp).alpha(if (enabled) 1f else .38f).clip(CircleShape)
            .hyperPressScale(enabled, source).background(if (checked) colors.primary else colors.outline)
            .padding(3.dp), contentAlignment = Alignment.CenterStart) {
            Box(Modifier.offset(x = 20.dp * progress.value).size(22.dp)
                .background(if (checked) colors.onPrimary else colors.surfaceContainerLowest, CircleShape))
        }
    }
}

/** Decorative indicator. Its selectable row owns the radio role and selection. */
@Composable
internal fun ThetaChoiceIndicator(selected: Boolean, enabled: Boolean) {
    if (!LocalThetaThemeTokens.current.hyper) {
        RadioButton(selected, onClick = null, enabled = enabled)
        return
    }
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.size(22.dp).alpha(if (enabled) 1f else .38f)) {
        val width = 1.6.dp.toPx()
        if (selected) {
            drawCircle(colors.primary)
            val mark = Path().apply {
                moveTo(size.width * .26f, size.height * .52f)
                lineTo(size.width * .43f, size.height * .67f)
                lineTo(size.width * .74f, size.height * .35f)
            }
            drawPath(mark, colors.onPrimary, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else drawCircle(colors.outline, radius = size.minDimension / 2 - width / 2, style = Stroke(width))
    }
}
