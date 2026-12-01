package io.github.bytejuno.thetacore.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Internal semantic tokens; safety colors always come from Material's error scheme. */
internal data class ThetaThemeTokens(
    val canvas: Color,
    val userBubbleContainer: Color,
    val onUserBubble: Color,
    val composerContainer: Color,
    val brandAccent: Color,
    val assistantText: Color = Color.Unspecified,
    val capsuleContainer: Color = composerContainer,
    val onCapsule: Color = onUserBubble,
    val cornerScale: Float = 1f,
    val messageStyle: MessageStyle = MessageStyle.EDITORIAL,
    val contentGap: Dp = 12.dp,
    val smallGap: Dp = 8.dp,
    val pageInset: Dp = 16.dp,
) {
    val capsule get() = RoundedCornerShape((24 * cornerScale).dp)
    val bubbleShape get() = RoundedCornerShape(
        topStart = (20 * cornerScale).dp,
        topEnd = (20 * cornerScale).dp,
        bottomStart = (20 * cornerScale).dp,
        bottomEnd = (6 * cornerScale).dp,
    )
    val cardShape get() = RoundedCornerShape((18 * cornerScale).dp)
    val statusShape get() = RoundedCornerShape((12 * cornerScale).dp)
    val messageGap get() = if (messageStyle == MessageStyle.COMPACT) 6.dp else 18.dp
}

internal val LocalThetaThemeTokens = staticCompositionLocalOf { thetaTokens(thetaBrandScheme(false)) }

private val ThetaTypography = Typography(
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 30.sp, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 26.sp, letterSpacing = (-0.1).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 15.5.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.5.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.5.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.5.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ThetaTheme(systemDark: Boolean = isSystemInDarkTheme(), manager: io.github.bytejuno.thetacore.plugin.PluginManager? = null,
    content: @Composable () -> Unit) {
    val context = LocalContext.current
    val state = rememberThemePreferenceState(manager)
    val dark = state.preference.isDark(systemDark)
    val choices = rememberPluginThemeChoices(manager)
    fun base(isDark: Boolean, dynamic: Boolean): ColorScheme = if (dynamic && Build.VERSION.SDK_INT >= 31) {
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else thetaBrandScheme(isDark)
    val available = choices.themes.filter { theme -> listOf(false, true).all { mode ->
        resolvePluginTheme(theme, base(mode, theme.useDynamicColor), mode) != null
    } }
    val theme = available.singleOrNull { it.key == state.preference.themeKey }
    val resolved = theme?.let { resolvePluginTheme(it, base(dark, it.useDynamicColor), dark) }
    val colors = resolved?.colors ?: base(dark, state.preference.themeKey == null && state.preference.dynamic)
    val preferenceRevision = state.revision
    LaunchedEffect(state.preference, preferenceRevision, state.loading, state.saving, choices.loading, available) {
        val key = state.preference.themeKey
        if (key != null && !state.loading && !state.saving && !state.failed && !choices.loading && available.none { it.key == key })
            state.clearUnavailableTheme(key, preferenceRevision)
    }
    CompositionLocalProvider(LocalThetaThemeTokens provides (resolved?.tokens ?: thetaTokens(colors)),
        LocalThemePreferenceState provides state, LocalThemeChoices provides choices.copy(themes = available)) {
        // Compose's platform MotionDurationScale remains in charge (including system scale 0).
        MaterialTheme(colorScheme = colors, typography = ThetaTypography, shapes = themeShapes(theme?.cornerScale ?: 1f),
            motionScheme = MotionScheme.expressive(), content = content)
    }
}

internal fun themeShapes(scale: Float) = Shapes(
    extraSmall = RoundedCornerShape((6 * scale).dp),
    small = RoundedCornerShape((10 * scale).dp),
    medium = RoundedCornerShape((14 * scale).dp),
    large = RoundedCornerShape((18 * scale).dp),
    extraLarge = RoundedCornerShape((26 * scale).dp),
)
