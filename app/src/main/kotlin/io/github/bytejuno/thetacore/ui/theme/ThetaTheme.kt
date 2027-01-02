package io.github.bytejuno.thetacore.ui.theme

import android.app.Activity
import android.app.ActivityManager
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
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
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
    val sheetCorner get() = corner(Corner.SHEET)
    val sheetShape get() = RoundedCornerShape(topStart = sheetCorner, topEnd = sheetCorner)
    val drawerCorner get() = corner(Corner.DOCK)
    val capsuleCorner get() = corner(Corner.DOCK)
    val capsule get() = shape(Corner.DOCK)
    val bubbleCorner get() = corner(Corner.BUBBLE)
    /** The corner nearest the sender stays tight, pointing the bubble at its author. */
    val bubbleTail get() = corner(Corner.TAG)
    val bubbleShape get() = RoundedCornerShape(
        topStart = bubbleCorner,
        topEnd = bubbleCorner,
        bottomStart = bubbleCorner,
        bottomEnd = bubbleTail,
    )
    val cardCorner get() = corner(Corner.CARD)
    val cardShape get() = shape(Corner.CARD)
    val statusCorner get() = corner(Corner.TILE)
    val statusShape get() = shape(Corner.TILE)
    val messageGap get() = if (messageStyle == MessageStyle.COMPACT) 6.dp else 18.dp
}

internal val LocalThetaThemeTokens = staticCompositionLocalOf { thetaTokens(thetaBrandScheme(false)) }
internal val LocalBackGestures = staticCompositionLocalOf { BackGestures() }
internal val LocalEnableBlur = staticCompositionLocalOf { backdropShaderSupported }

internal val ColorScheme.disabledContentColor: Color get() = onSurface.copy(alpha = .56f)

private fun readingStyle(size: Float, height: Float, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontSize = size.sp,
    lineHeight = (size * height).sp,
    fontWeight = weight,
    letterSpacing = 0.sp,
    lineHeightStyle = EditorialLineHeightStyle,
)

private val ThetaTypography = Typography(
    headlineLarge = readingStyle(26f, 1.3f, FontWeight.SemiBold),
    headlineMedium = readingStyle(22f, 1.3f, FontWeight.SemiBold),
    headlineSmall = readingStyle(20f, 1.35f, FontWeight.SemiBold),
    titleLarge = readingStyle(18f, 1.4f, FontWeight.SemiBold),
    titleMedium = readingStyle(16f, 1.45f, FontWeight.SemiBold),
    titleSmall = readingStyle(14f, 1.45f, FontWeight.SemiBold),
    bodyLarge = readingStyle(16f, 1.65f),
    bodyMedium = readingStyle(14f, 1.55f),
    bodySmall = readingStyle(13f, 1.5f),
    labelLarge = readingStyle(14f, 1.4f, FontWeight.SemiBold),
    labelMedium = readingStyle(12f, 1.4f, FontWeight.SemiBold),
    labelSmall = readingStyle(11.5f, 1.4f),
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
    val configuration = LocalConfiguration.current
    fun base(isDark: Boolean, dynamic: Boolean) = systemPalette(context, isDark, dynamic)
    val available = choices.themes.filter { theme -> listOf(false, true).all { mode ->
        resolvePluginTheme(theme, base(mode, theme.useDynamicColor), mode) != null
    } }
    io.github.bytejuno.thetacore.overlay.updateOverlayPluginThemes(available)
    val theme = available.singleOrNull { it.key == state.preference.themeKey }
    val resolved = theme?.let { resolvePluginTheme(it, base(dark, it.useDynamicColor), dark) }
    val preference = state.preference
    val (colors, tokens) = if (resolved != null) {
        ThemeAppearance(resolved.colors, resolved.tokens.copy(uiStyle = preference.uiStyle))
    } else {
        val fallback = if (preference.themeKey == null) preference else preference.copy(dynamic = false)
        remember(context, configuration, fallback, dark) { builtInTheme(fallback, dark, base(dark, fallback.dynamic)) }
    }
    val preferenceRevision = state.revision
    LaunchedEffect(state.preference, preferenceRevision, state.loading, state.saving, choices.loading, available) {
        val key = state.preference.themeKey
        if (key != null && !state.loading && !state.saving && !state.failed && !choices.loading && available.none { it.key == key })
            state.clearUnavailableTheme(key, preferenceRevision)
    }
    val sdkTokens = remember(colors, tokens, dark) { hostThetaUiTokens(colors, tokens, dark) }
    val page = remember { movableContentOf<@Composable () -> Unit> { body -> body() } }
    CompositionLocalProvider(LocalBackGestures provides preference.gestures,
        LocalEnableBlur provides (preference.enableBlur && backdropShaderSupported),
        LocalThemePreferenceState provides state, LocalThemeChoices provides choices.copy(themes = available)) {
        val providedContent: @Composable () -> Unit = {
            CompositionLocalProvider(
                androidx.compose.foundation.LocalIndication provides ThetaPress(ink = true),
                io.github.bytejuno.thetacore.sdk.ui.LocalThetaUiTokens provides sdkTokens,
                io.github.bytejuno.thetacore.sdk.ui.LocalThetaUiKit provides HostThetaUiKit,
                io.github.bytejuno.thetacore.sdk.ui.LocalThetaPairing provides HostPairing,
            ) { page(content) }
        }
        DisplayScaling(preference.sizes) {
            ThetaAppearanceTheme(ThemeAppearance(colors, tokens), dark, updateTaskDescription = true) {
                if (tokens.hyper && !LocalThetaGlassHostMounted.current) {
                    ThetaGlassRootHost(content = providedContent)
                } else {
                    providedContent()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ThetaAppearanceTheme(
    appearance: ThemeAppearance,
    dark: Boolean,
    updateTaskDescription: Boolean = false,
    content: @Composable () -> Unit,
) {
    val (colors, tokens) = appearance
    val view = LocalView.current
    val surfaceColor = colors.surface.toArgb()
    SideEffect {
        if (updateTaskDescription && !view.isInEditMode && Build.VERSION.SDK_INT >= 33) {
            val activity = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
                .filterIsInstance<Activity>().firstOrNull()
            activity?.setTaskDescription(
                ActivityManager.TaskDescription.Builder()
                    .setPrimaryColor(surfaceColor)
                    .setBackgroundColor(surfaceColor)
                    .setStatusBarColor(surfaceColor)
                    .setNavigationBarColor(surfaceColor)
                    .build(),
            )
        }
    }
    CompositionLocalProvider(LocalThetaThemeTokens provides tokens) {
        MaterialTheme(
            colorScheme = colors,
            typography = ThetaTypography,
            shapes = themeShapes(tokens.uiStyle, tokens.cornerScale),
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

/** Material components fall back to these when no shape is passed, so they follow the same ladder. */
internal fun themeShapes(style: UiStyle, scale: Float) = Shapes(
    extraSmall = RoundedCornerShape(Corner.TAG.size(style, scale)),
    small = RoundedCornerShape(Corner.CONTROL.size(style, scale)),
    medium = RoundedCornerShape(Corner.TILE.size(style, scale)),
    large = RoundedCornerShape(Corner.CARD.size(style, scale)),
    extraLarge = RoundedCornerShape(Corner.SHEET.size(style, scale)),
)
