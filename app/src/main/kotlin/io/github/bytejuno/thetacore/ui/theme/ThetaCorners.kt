package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.squircle.addSquircleRect

/**
 * The only corner sizes host UI may use. Screens pick a role, never a number, so a style owns its
 * whole radius ladder and a theme pack's cornerScale reaches every surface.
 */
internal enum class Corner(val hyper: Int, val material: Int) {
    /** Thumbnails and marks a few dp tall. */
    MICRO(6, 4),
    /** Badges and tappable text runs. */
    TAG(8, 8),
    /** Chips, text and icon buttons, code frames. */
    CONTROL(12, 12),
    /** Fields, menus, icon plates and panels that sit inside a card or in the message flow. */
    TILE(14, 16),
    /** Top-level groups on a page canvas, and the full-size buttons beside them. */
    CARD(16, 20),
    /** The user's own message. */
    BUBBLE(20, 20),
    /** Floating chrome: composer, capsules, drawer edge. */
    DOCK(24, 28),
    /** Bottom sheets and dialogs. */
    SHEET(28, 28),
    ;

    fun size(style: UiStyle, scale: Float): Dp = ((if (style == UiStyle.HYPER) hyper else material) * scale).dp
}

/** Continuous-curvature corners from Miuix's own path, usable anywhere Compose takes a Shape. */
internal data class SquircleShape(private val radius: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val corner = with(density) { radius.toPx() }
        val limit = size.minDimension / 2f
        // At half the short side a continuous corner has no straight run left to blend into.
        if (corner <= 0f || corner >= limit) return RoundedCornerShape(radius).createOutline(size, layoutDirection, density)
        return Outline.Generic(Path().apply { addSquircleRect(size.width, size.height, corner) })
    }
}

internal fun ThetaThemeTokens.corner(role: Corner): Dp = role.size(uiStyle, cornerScale)

internal fun ThetaThemeTokens.shape(role: Corner): Shape =
    if (hyper) SquircleShape(corner(role)) else RoundedCornerShape(corner(role))

@Composable
internal fun thetaCorner(role: Corner): Dp = LocalThetaThemeTokens.current.corner(role)

@Composable
internal fun thetaShape(role: Corner): Shape = LocalThetaThemeTokens.current.shape(role)
