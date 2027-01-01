package io.github.bytejuno.thetacore.ui.theme

import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.Colors as MiuixColors
import top.yukonga.miuix.kmp.theme.darkColorScheme as miuixDarkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme as miuixLightColorScheme

private val BRAND_HEX = Regex("#[0-9a-fA-F]{6}")
internal const val APPEARANCE_STORE = "theta-appearance"
internal const val DYNAMIC_KEY = "dynamic"

internal fun brandColor(hex: String): Color {
    require(BRAND_HEX.matches(hex))
    return Color(0xFF000000 or hex.substring(1).toLong(16))
}

/** Miuix classic is shared by both renderers. Keep text accents legible even on raised cards. */
private fun classicScheme(dark: Boolean): ColorScheme {
    val native = if (dark) miuixDarkColorScheme() else miuixLightColorScheme()
    fun tone(day: String, night: String) = brandColor(if (dark) night else day)
    val canvas = tone("#F7F7F7", "#141414")
    val ink = tone("#111111", "#F2F2F2")
    val raised = tone("#DFDFDF", "#363636")
    val panel = tone("#E6E6E6", "#2F2F2F")
    val muted = tone("#555555", "#B0B0B0")
    val accent = (0..20).firstNotNullOf { step ->
        androidx.compose.ui.graphics.lerp(native.primary, ink, step / 20f)
            .takeIf { themeContrast(it, raised) >= 4.7 }
    }
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = accent, onPrimary = if (dark) Color.Black else Color.White,
        primaryContainer = panel, onPrimaryContainer = ink, surfaceTint = accent,
        inversePrimary = if (dark) Color.DarkGray else Color.LightGray,
        secondary = muted, onSecondary = canvas, secondaryContainer = panel, onSecondaryContainer = ink,
        tertiary = muted, onTertiary = canvas, tertiaryContainer = panel, onTertiaryContainer = ink,
        background = canvas, surface = canvas, onBackground = ink, onSurface = ink,
        inverseSurface = ink, inverseOnSurface = canvas, onSurfaceVariant = muted,
        surfaceDim = if (dark) canvas else raised, surfaceBright = if (dark) raised else Color.White,
        surfaceContainerLowest = tone("#FFFFFF", "#101010"), surfaceContainerLow = tone("#F3F3F3", "#222222"),
        surfaceContainer = tone("#ECECEC", "#282828"), surfaceVariant = tone("#ECECEC", "#282828"),
        surfaceContainerHigh = panel, surfaceContainerHighest = raised,
        outline = tone("#777777", "#8C8C8C"), outlineVariant = tone("#B3B3B3", "#5E5E5E"),
        errorContainer = tone("#FFE2DE", "#592328"),
    )
}

internal fun thetaBrandScheme(dark: Boolean): ColorScheme = classicScheme(dark)
internal fun hyperBrandScheme(dark: Boolean): ColorScheme = classicScheme(dark)

/** Preserve dynamic accent roles while switching to HyperOS neutral high-contrast surfaces. */
internal fun hyperSurfaceOverlay(colors: ColorScheme, dark: Boolean): ColorScheme {
    val neutral = hyperBrandScheme(dark)
    return colors.copy(
        background = neutral.background,
        surface = neutral.surface,
        onBackground = neutral.onBackground,
        onSurface = neutral.onSurface,
        onSurfaceVariant = neutral.onSurfaceVariant,
        surfaceVariant = neutral.surfaceVariant,
        surfaceContainerLowest = neutral.surfaceContainerLowest,
        surfaceContainerLow = neutral.surfaceContainerLow,
        surfaceContainer = neutral.surfaceContainer,
        surfaceContainerHigh = neutral.surfaceContainerHigh,
        surfaceContainerHighest = neutral.surfaceContainerHighest,
        outline = neutral.outline,
        outlineVariant = neutral.outlineVariant,
    )
}

/** Bridge Theta's active Material ColorScheme (classic, dynamic, or plugin) into MiuixTheme. */
internal fun miuixColorsFrom(colors: ColorScheme, dark: Boolean): MiuixColors {
    val disabledContent = colors.onSurface.copy(alpha = 0.38f)
    return if (dark) {
        miuixDarkColorScheme(
            primary = colors.primary,
            onPrimary = colors.onPrimary,
            primaryVariant = colors.primary,
            onPrimaryVariant = colors.onPrimaryContainer,
            disabledPrimary = colors.primary.copy(alpha = 0.38f),
            disabledOnPrimary = colors.onPrimary.copy(alpha = 0.38f),
            disabledPrimaryButton = colors.primary.copy(alpha = 0.12f),
            disabledOnPrimaryButton = disabledContent,
            disabledPrimarySlider = colors.primary.copy(alpha = 0.38f),
            primaryContainer = colors.primaryContainer,
            onPrimaryContainer = colors.onPrimaryContainer,
            error = colors.error,
            onError = colors.onError,
            errorContainer = colors.errorContainer,
            onErrorContainer = colors.onErrorContainer,
            secondary = colors.secondary,
            onSecondary = colors.onSecondary,
            secondaryVariant = colors.secondaryContainer,
            onSecondaryVariant = colors.onSecondaryContainer,
            disabledSecondary = colors.surfaceContainerHigh,
            disabledOnSecondary = disabledContent,
            disabledSecondaryVariant = colors.surfaceContainerHighest,
            disabledOnSecondaryVariant = disabledContent,
            secondaryContainer = colors.secondaryContainer,
            onSecondaryContainer = colors.onSecondaryContainer,
            secondaryContainerVariant = colors.secondaryContainer,
            onSecondaryContainerVariant = colors.onSecondaryContainer,
            tertiaryContainer = colors.tertiaryContainer,
            onTertiaryContainer = colors.onTertiaryContainer,
            tertiaryContainerVariant = colors.tertiaryContainer,
            background = colors.background,
            onBackground = colors.onBackground,
            onBackgroundVariant = colors.onSurfaceVariant,
            surface = colors.surface,
            onSurface = colors.onSurface,
            surfaceVariant = colors.surfaceVariant,
            onSurfaceSecondary = colors.onSurface.copy(alpha = 0.88f),
            onSurfaceVariantSummary = colors.onSurface.copy(alpha = 0.65f),
            onSurfaceVariantActions = colors.onSurface.copy(alpha = 0.48f),
            disabledOnSurface = disabledContent,
            surfaceContainer = colors.surfaceContainer,
            onSurfaceContainer = colors.onSurface,
            onSurfaceContainerVariant = colors.onSurfaceVariant,
            surfaceContainerHigh = colors.surfaceContainerHigh,
            onSurfaceContainerHigh = colors.onSurfaceVariant,
            surfaceContainerHighest = colors.surfaceContainerHighest,
            onSurfaceContainerHighest = colors.onSurface,
            outline = colors.outline,
            dividerLine = colors.outlineVariant.copy(alpha = 0.22f),
            windowDimming = colors.scrim.copy(alpha = 0.6f),
            sliderKeyPoint = colors.primary,
            sliderKeyPointForeground = colors.onPrimary,
            sliderBackground = colors.surfaceContainerHighest,
        )
    } else {
        miuixLightColorScheme(
            primary = colors.primary,
            onPrimary = colors.onPrimary,
            primaryVariant = colors.primary,
            onPrimaryVariant = colors.onPrimaryContainer,
            disabledPrimary = colors.primary.copy(alpha = 0.38f),
            disabledOnPrimary = colors.onPrimary.copy(alpha = 0.38f),
            disabledPrimaryButton = colors.primary.copy(alpha = 0.12f),
            disabledOnPrimaryButton = disabledContent,
            disabledPrimarySlider = colors.primary.copy(alpha = 0.38f),
            primaryContainer = colors.primaryContainer,
            onPrimaryContainer = colors.onPrimaryContainer,
            error = colors.error,
            onError = colors.onError,
            errorContainer = colors.errorContainer,
            onErrorContainer = colors.onErrorContainer,
            secondary = colors.secondary,
            onSecondary = colors.onSecondary,
            secondaryVariant = colors.secondaryContainer,
            onSecondaryVariant = colors.onSecondaryContainer,
            disabledSecondary = colors.surfaceContainerHigh,
            disabledOnSecondary = disabledContent,
            disabledSecondaryVariant = colors.surfaceContainerHighest,
            disabledOnSecondaryVariant = disabledContent,
            secondaryContainer = colors.secondaryContainer,
            onSecondaryContainer = colors.onSecondaryContainer,
            secondaryContainerVariant = colors.secondaryContainer,
            onSecondaryContainerVariant = colors.onSecondaryContainer,
            tertiaryContainer = colors.tertiaryContainer,
            onTertiaryContainer = colors.onTertiaryContainer,
            tertiaryContainerVariant = colors.tertiaryContainer,
            background = colors.background,
            onBackground = colors.onBackground,
            onBackgroundVariant = colors.onSurfaceVariant,
            surface = colors.surface,
            onSurface = colors.onSurface,
            surfaceVariant = colors.surfaceVariant,
            onSurfaceSecondary = colors.onSurface.copy(alpha = 0.86f),
            onSurfaceVariantSummary = colors.onSurface.copy(alpha = 0.56f),
            onSurfaceVariantActions = colors.onSurface.copy(alpha = 0.44f),
            disabledOnSurface = disabledContent,
            surfaceContainer = colors.surfaceContainer,
            onSurfaceContainer = colors.onSurface,
            onSurfaceContainerVariant = colors.onSurfaceVariant,
            surfaceContainerHigh = colors.surfaceContainerHigh,
            onSurfaceContainerHigh = colors.onSurfaceVariant,
            surfaceContainerHighest = colors.surfaceContainerHighest,
            onSurfaceContainerHighest = colors.onSurface,
            outline = colors.outline,
            dividerLine = colors.outlineVariant.copy(alpha = 0.16f),
            windowDimming = colors.scrim.copy(alpha = 0.3f),
            sliderKeyPoint = colors.primary,
            sliderKeyPointForeground = colors.onPrimary,
            sliderBackground = colors.surfaceContainerHighest,
        )
    }
}

// Progressive blur samples a child shader. Some renderers expose RuntimeShader but
// reject child.eval() only when the first non-empty backdrop is drawn.
internal val backdropShaderSupported: Boolean by lazy {
    try {
        android.graphics.RuntimeShader(
            "uniform shader child; half4 main(float2 p) { return child.eval(p); }"
        )
        true
    } catch (_: IllegalArgumentException) {
        false
    }
}

// The squircle AGSL uses `layout(color)`, which Android 13 (API 33) rejects.
internal val squircleShaderSupported: Boolean by lazy {
    Build.VERSION.SDK_INT >= 34 && runCatching {
        android.graphics.RuntimeShader("layout(color) uniform half4 c; half4 main(float2 p) { return c; }")
        true
    }.getOrDefault(false)
}

internal fun hyperUserBubbleColors(colors: ColorScheme, dark: Boolean, dynamic: Boolean): Pair<Color, Color> {
    // Light, neutral bubble surface paired with full-ink foreground for calm reading contrast.
    return colors.surfaceContainerHigh to colors.onSurface
}

/** Semantic positive status badge pair (container, content) with >= 4.5:1 contrast. */
internal fun thetaStatusPositiveColors(dark: Boolean): Pair<Color, Color> =
    if (dark) brandColor("#183526") to brandColor("#81C995")
    else brandColor("#E6F4EA") to brandColor("#137333")

internal fun thetaTokens(colors: ColorScheme): ThetaThemeTokens {
    val isDark = colors.surface.luminance() < 0.5f
    val elevated = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    return ThetaThemeTokens(
        canvas = colors.background,
        userBubbleContainer = colors.primaryContainer,
        onUserBubble = colors.onPrimaryContainer,
        composerContainer = elevated,
        brandAccent = colors.primary,
        assistantText = colors.onSurface,
        capsuleContainer = colors.surfaceContainerLow,
        onCapsule = colors.onSurfaceVariant,
    )
}
