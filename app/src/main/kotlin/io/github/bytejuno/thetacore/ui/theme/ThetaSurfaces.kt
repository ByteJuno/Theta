package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Raised groups on the reading canvas, including the sidebars and action lists. */
@Composable
internal fun thetaPanelColor(): Color {
    val colors = MaterialTheme.colorScheme
    return if (colors.surface.luminance() < .5f) colors.surfaceContainerHigh else colors.surfaceContainerLowest
}

/** A leading list icon leaves the group surface visible and inherits its semantic tint. */
@Composable
internal fun ThetaLeadingIcon(
    icon: Int,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    enabled: Boolean = true,
) {
    val ink = thetaStateColor(if (enabled) tint else MaterialTheme.colorScheme.disabledContentColor)
    Box(modifier.size(28.dp), contentAlignment = Alignment.Center) {
        Icon(thetaIconPainter(icon), null, Modifier.size(22.dp), tint = ink)
    }
}

@Composable
internal fun ThetaIconTile(
    icon: Int,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    tint: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
) {
    val ink = thetaStateColor(if (enabled) tint else MaterialTheme.colorScheme.disabledContentColor)
    Box(modifier.size(size).background(ink.copy(alpha = if (enabled) .095f else .04f), thetaShape(Corner.CONTROL)),
        contentAlignment = Alignment.Center) {
        Icon(thetaIconPainter(icon), null, Modifier.size(size * .56f), tint = ink)
    }
}
