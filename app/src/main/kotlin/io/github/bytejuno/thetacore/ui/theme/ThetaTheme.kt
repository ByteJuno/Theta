package io.github.bytejuno.thetacore.ui.theme

import android.app.Activity
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.theme.MiuixTheme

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
    val uiStyle: UiStyle = UiStyle.MATERIAL3,
    val smallGap: Dp = 8.dp,
    val pageInset: Dp = 16.dp,
) {
    val hyper get() = uiStyle == UiStyle.HYPER
    val contentGap get() = if (hyper) 14.dp else 12.dp
    val borderWidth get() = if (hyper) 0.dp else 0.7.dp
    fun cardBorder(color: Color) = if (hyper) null else androidx.compose.foundation.BorderStroke(borderWidth, color)
    val sheetCorner get() = if (hyper) 28.dp else 26.dp
    val sheetShape get() = RoundedCornerShape(topStart = sheetCorner, topEnd = sheetCorner)
    val drawerCorner get() = if (hyper) 26.dp else 24.dp
    val capsuleCorner get() = ((if (hyper) 22 else 24) * cornerScale).dp
    val capsule get() = RoundedCornerShape(capsuleCorner)
    val bubbleCorner get() = (20 * cornerScale).dp
    val bubbleShape get() = RoundedCornerShape(
        topStart = bubbleCorner,
        topEnd = bubbleCorner,
        bottomStart = bubbleCorner,
        bottomEnd = (6 * cornerScale).dp,
    )
    val cardCorner get() = ((if (hyper) 18 else 18) * cornerScale).dp
    val cardShape get() = RoundedCornerShape(cardCorner)
    val statusCorner get() = ((if (hyper) 16 else 12) * cornerScale).dp
    val statusShape get() = RoundedCornerShape(statusCorner)
    val messageGap get() = if (messageStyle == MessageStyle.COMPACT) 6.dp else 18.dp
}

internal val LocalThetaThemeTokens = staticCompositionLocalOf { thetaTokens(thetaBrandScheme(false)) }

internal val ColorScheme.disabledContentColor: Color get() = onSurface.copy(alpha = .56f)

private val ThetaTypography = Typography(
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 30.sp, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 26.sp, letterSpacing = (-0.1).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 24.5.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.5.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.5.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

private val HyperTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 23.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 21.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.5.sp, lineHeight = 15.sp),
)

// Material effects springs are critically damped; use their matching speeds for spatial motion too.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private object HyperMotion : MotionScheme by MotionScheme.standard() {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = defaultEffectsSpec()
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = fastEffectsSpec()
    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = slowEffectsSpec()
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ThetaTheme(systemDark: Boolean = isSystemInDarkTheme(), manager: io.github.bytejuno.thetacore.plugin.PluginManager? = null,
    content: @Composable () -> Unit) {
    val context = LocalContext.current
    val state = rememberThemePreferenceState(manager)
    val dark = state.preference.isDark(systemDark)
    val view = LocalView.current
    SideEffect {
        if (!view.isInEditMode) {
            val activity = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
                .filterIsInstance<Activity>().firstOrNull()
            activity?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
    }
    val choices = rememberPluginThemeChoices(manager)
    fun base(isDark: Boolean, dynamic: Boolean): ColorScheme = if (dynamic && Build.VERSION.SDK_INT >= 31) {
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else thetaBrandScheme(isDark)
    val available = choices.themes.filter { theme -> listOf(false, true).all { mode ->
        resolvePluginTheme(theme, base(mode, theme.useDynamicColor), mode) != null
    } }
    val theme = available.singleOrNull { it.key == state.preference.themeKey }
    val resolved = theme?.let { resolvePluginTheme(it, base(dark, it.useDynamicColor), dark) }
    val preference = state.preference
    val colors = when {
        resolved != null -> resolved.colors
        preference.uiStyle == UiStyle.HYPER && !preference.dynamic && preference.themeKey == null -> hyperBrandScheme(dark)
        preference.uiStyle == UiStyle.HYPER && preference.dynamic && preference.themeKey == null ->
            hyperSurfaceOverlay(base(dark, true), dark)
        else -> base(dark, preference.themeKey == null && preference.dynamic)
    }
    val baseTokens = resolved?.tokens ?: thetaTokens(colors)
    val (hyperBubbleBg, hyperBubbleFg) = if (resolved == null && preference.uiStyle == UiStyle.HYPER) {
        hyperUserBubbleColors(colors, dark, preference.dynamic)
    } else {
        baseTokens.userBubbleContainer to baseTokens.onUserBubble
    }
    val tokens = baseTokens.copy(
        uiStyle = preference.uiStyle,
        userBubbleContainer = hyperBubbleBg,
        onUserBubble = hyperBubbleFg,
        capsuleContainer = if (resolved == null && preference.uiStyle == UiStyle.HYPER) baseTokens.composerContainer
            else baseTokens.capsuleContainer,
    )
    val preferenceRevision = state.revision
    LaunchedEffect(state.preference, preferenceRevision, state.loading, state.saving, choices.loading, available) {
        val key = state.preference.themeKey
        if (key != null && !state.loading && !state.saving && !state.failed && !choices.loading && available.none { it.key == key })
            state.clearUnavailableTheme(key, preferenceRevision)
    }
    CompositionLocalProvider(LocalThetaThemeTokens provides tokens,
        LocalThemePreferenceState provides state, LocalThemeChoices provides choices.copy(themes = available)) {
        // Compose's platform MotionDurationScale remains in charge (including system scale 0).
        MaterialTheme(
            colorScheme = colors,
            typography = if (tokens.hyper) HyperTypography else ThetaTypography,
            shapes = themeShapes(theme?.cornerScale ?: 1f),
            motionScheme = if (tokens.hyper) HyperMotion else MotionScheme.expressive(),
        ) {
            if (tokens.hyper) {
                val miuixColors = remember(colors, dark) { miuixColorsFrom(colors, dark) }
                CompositionLocalProvider(LocalSquircleEnabled provides squircleShaderSupported) {
                    MiuixTheme(colors = miuixColors, content = content)
                }
            } else {
                content()
            }
        }
    }
}

internal fun themeShapes(scale: Float) = Shapes(
    extraSmall = RoundedCornerShape((6 * scale).dp),
    small = RoundedCornerShape((10 * scale).dp),
    medium = RoundedCornerShape((14 * scale).dp),
    large = RoundedCornerShape((18 * scale).dp),
    extraLarge = RoundedCornerShape((26 * scale).dp),
)
