package io.github.bytejuno.thetacore.sdk.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Visual style currently active in the Theta host. */
enum class ThetaUiStyle {
    HYPER,
    MATERIAL3,
}

/** Semantic typography roles resolved against the host's active typeface and display scale. */
enum class ThetaTextRole {
    HEADLINE,
    TITLE_LARGE,
    TITLE_MEDIUM,
    TITLE_SMALL,
    BODY_LARGE,
    BODY_MEDIUM,
    BODY_SMALL,
    LABEL_LARGE,
    LABEL_MEDIUM,
    LABEL_SMALL,
}

/**
 * Host-provided design tokens exposed to plugins without leaking third-party UI libraries.
 *
 * Implemented as an interface with a builder rather than a Kotlin `data class` to keep binary
 * compatibility across SDK releases.
 */
interface ThetaUiTokens {
    val style: ThetaUiStyle
    val isDark: Boolean
    val isHyper: Boolean get() = style == ThetaUiStyle.HYPER

    val canvas: Color
    val surface: Color
    val cardContainer: Color
    val surfaceContainer: Color
    val surfaceContainerHigh: Color
    val primary: Color
    val onPrimary: Color
    val primaryContainer: Color
    val onPrimaryContainer: Color
    val onSurface: Color
    val onSurfaceVariant: Color
    val disabledContent: Color
    val outline: Color
    val outlineVariant: Color
    val error: Color
    val onError: Color
    val errorContainer: Color
    val onErrorContainer: Color
    val brandAccent: Color
    val userBubbleContainer: Color
    val onUserBubble: Color
    val composerContainer: Color

    val pageInset: Dp
    val contentGap: Dp
    val smallGap: Dp
    val cardCorner: Dp
    val statusCorner: Dp
    val sheetCorner: Dp
    val cornerScale: Float

    val cardShape: Shape
    val statusShape: Shape
    val sheetShape: Shape
}

/** Mutable builder for [ThetaUiTokens]. */
class ThetaUiTokensBuilder {
    var style: ThetaUiStyle = ThetaUiStyle.HYPER
    var isDark: Boolean = false

    var canvas: Color = Color(0xFFF5F6F8)
    var surface: Color = Color(0xFFF5F6F8)
    var cardContainer: Color = Color(0xFFFFFFFF)
    var surfaceContainer: Color = Color(0xFFEFEFEF)
    var surfaceContainerHigh: Color = Color(0xFFEAEAEA)
    var primary: Color = Color(0xFF0B57D0)
    var onPrimary: Color = Color(0xFFFFFFFF)
    var primaryContainer: Color = Color(0xFFE3EEFF)
    var onPrimaryContainer: Color = Color(0xFF0A3685)
    var onSurface: Color = Color(0xFF111111)
    var onSurfaceVariant: Color = Color(0xFF595959)
    var disabledContent: Color = Color(0x8F111111)
    var outline: Color = Color(0xFF777777)
    var outlineVariant: Color = Color(0xFFB1B1B1)
    var error: Color = Color(0xFFB3261E)
    var onError: Color = Color(0xFFFFFFFF)
    var errorContainer: Color = Color(0xFFFFE2DE)
    var onErrorContainer: Color = Color(0xFF410E0B)
    var brandAccent: Color = Color(0xFFFFC94D)
    var userBubbleContainer: Color = Color(0xFF1466EA)
    var onUserBubble: Color = Color(0xFFFFFFFF)
    var composerContainer: Color = Color(0xFFFFFFFF)

    var pageInset: Dp = 16.dp
    var contentGap: Dp = 14.dp
    var smallGap: Dp = 8.dp
    var cardCorner: Dp = 18.dp
    var statusCorner: Dp = 16.dp
    var sheetCorner: Dp = 28.dp
    var cornerScale: Float = 1f

    var cardShape: Shape? = null
    var statusShape: Shape? = null
    var sheetShape: Shape? = null

    fun build(): ThetaUiTokens = ThetaUiTokensImpl(
        style = style,
        isDark = isDark,
        canvas = canvas,
        surface = surface,
        cardContainer = cardContainer,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        onSurface = onSurface,
        onSurfaceVariant = onSurfaceVariant,
        disabledContent = disabledContent,
        outline = outline,
        outlineVariant = outlineVariant,
        error = error,
        onError = onError,
        errorContainer = errorContainer,
        onErrorContainer = onErrorContainer,
        brandAccent = brandAccent,
        userBubbleContainer = userBubbleContainer,
        onUserBubble = onUserBubble,
        composerContainer = composerContainer,
        pageInset = pageInset,
        contentGap = contentGap,
        smallGap = smallGap,
        cardCorner = cardCorner,
        statusCorner = statusCorner,
        sheetCorner = sheetCorner,
        cornerScale = cornerScale,
        cardShape = cardShape ?: RoundedCornerShape(cardCorner),
        statusShape = statusShape ?: RoundedCornerShape(statusCorner),
        sheetShape = sheetShape ?: RoundedCornerShape(topStart = sheetCorner, topEnd = sheetCorner),
    )
}

/** Creates an immutable [ThetaUiTokens] snapshot using [ThetaUiTokensBuilder]. */
fun thetaUiTokens(block: ThetaUiTokensBuilder.() -> Unit = {}): ThetaUiTokens =
    ThetaUiTokensBuilder().apply(block).build()

private class ThetaUiTokensImpl(
    override val style: ThetaUiStyle,
    override val isDark: Boolean,
    override val canvas: Color,
    override val surface: Color,
    override val cardContainer: Color,
    override val surfaceContainer: Color,
    override val surfaceContainerHigh: Color,
    override val primary: Color,
    override val onPrimary: Color,
    override val primaryContainer: Color,
    override val onPrimaryContainer: Color,
    override val onSurface: Color,
    override val onSurfaceVariant: Color,
    override val disabledContent: Color,
    override val outline: Color,
    override val outlineVariant: Color,
    override val error: Color,
    override val onError: Color,
    override val errorContainer: Color,
    override val onErrorContainer: Color,
    override val brandAccent: Color,
    override val userBubbleContainer: Color,
    override val onUserBubble: Color,
    override val composerContainer: Color,
    override val pageInset: Dp,
    override val contentGap: Dp,
    override val smallGap: Dp,
    override val cardCorner: Dp,
    override val statusCorner: Dp,
    override val sheetCorner: Dp,
    override val cornerScale: Float,
    override val cardShape: Shape,
    override val statusShape: Shape,
    override val sheetShape: Shape,
) : ThetaUiTokens

private fun defaultThetaUiTokens(): ThetaUiTokens = thetaUiTokens()

/** Active design tokens injected by the Theta host, falling back to neutral defaults outside the host. */
val LocalThetaUiTokens = staticCompositionLocalOf<ThetaUiTokens> { defaultThetaUiTokens() }

/** Back navigation callback provided by the host while displaying a plugin page or session view. */
val LocalThetaPageBack = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Convenient read-only accessors for the active Theta host theme and navigation context. */
object ThetaUi {
    val tokens: ThetaUiTokens
        @Composable @ReadOnlyComposable get() = LocalThetaUiTokens.current

    val style: ThetaUiStyle
        @Composable @ReadOnlyComposable get() = LocalThetaUiTokens.current.style

    val isHyper: Boolean
        @Composable @ReadOnlyComposable get() = LocalThetaUiTokens.current.isHyper

    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = LocalThetaUiTokens.current.isDark

    val onBack: (() -> Unit)?
        @Composable @ReadOnlyComposable get() = LocalThetaPageBack.current

    val isHostConnected: Boolean
        @Composable @ReadOnlyComposable get() = LocalThetaUiKit.current !== FallbackThetaUiKit
}
