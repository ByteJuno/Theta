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

internal fun thetaBrandScheme(dark: Boolean): ColorScheme = if (dark) darkColorScheme(
    primary = brandColor("#9BB9FF"),
    onPrimary = brandColor("#0A2259"),
    primaryContainer = brandColor("#1D3569"),
    onPrimaryContainer = brandColor("#DCE7FF"),
    secondary = brandColor("#94A3B8"),
    onSecondary = brandColor("#0F172A"),
    secondaryContainer = brandColor("#222B3E"),
    onSecondaryContainer = brandColor("#D6E2FA"),
    tertiary = brandColor("#5EEAD4"),
    onTertiary = brandColor("#042F2E"),
    tertiaryContainer = brandColor("#134E4A"),
    onTertiaryContainer = brandColor("#CCFBF1"),
    background = brandColor("#0E1015"),
    onBackground = brandColor("#ECEEF4"),
    surface = brandColor("#0E1015"),
    onSurface = brandColor("#ECEEF4"),
    surfaceVariant = brandColor("#1E222D"),
    onSurfaceVariant = brandColor("#A8B1C2"),
    surfaceContainerLowest = brandColor("#13161E"),
    surfaceContainerLow = brandColor("#1B1F29"),
    surfaceContainer = brandColor("#202532"),
    surfaceContainerHigh = brandColor("#272D3C"),
    surfaceContainerHighest = brandColor("#303748"),
    outline = brandColor("#636D82"),
    outlineVariant = brandColor("#505969"),
    errorContainer = brandColor("#592328"),
) else lightColorScheme(
    primary = brandColor("#2554C7"),
    onPrimary = Color.White,
    primaryContainer = brandColor("#E4ECFF"),
    onPrimaryContainer = brandColor("#102A6B"),
    secondary = brandColor("#475569"),
    onSecondary = Color.White,
    secondaryContainer = brandColor("#E6ECF7"),
    onSecondaryContainer = brandColor("#1A2B4C"),
    tertiary = brandColor("#0F766E"),
    onTertiary = Color.White,
    tertiaryContainer = brandColor("#CCFBF1"),
    onTertiaryContainer = brandColor("#134E4A"),
    background = brandColor("#F8F9FC"),
    onBackground = brandColor("#111827"),
    surface = brandColor("#F7F8FA"),
    onSurface = brandColor("#111827"),
    surfaceVariant = brandColor("#ECEFF5"),
    onSurfaceVariant = brandColor("#4B5568"),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = brandColor("#F3F5FA"),
    surfaceContainer = brandColor("#ECEFF7"),
    surfaceContainerHigh = brandColor("#E5E9F3"),
    surfaceContainerHighest = brandColor("#DCE1EC"),
    outline = brandColor("#7A8599"),
    outlineVariant = brandColor("#ADB5C3"),
    errorContainer = brandColor("#FFE2DE"),
)

/** Keep the host error roles when changing only the built-in brand palette. */
internal fun hyperBrandScheme(dark: Boolean): ColorScheme {
    fun tone(light: String, night: String) = brandColor(if (dark) night else light)
    val canvas = tone("#F7F7F7", "#141414")
    val text = tone("#111111", "#F2F2F2")
    return thetaBrandScheme(dark).copy(
        primary = tone("#0B57D0", "#87BAFF"), onPrimary = tone("#FFFFFF", "#001E4D"),
        primaryContainer = tone("#E3EEFF", "#143266"), onPrimaryContainer = tone("#0A3685", "#DCEAFF"),
        background = canvas, surface = canvas, onBackground = text, onSurface = text,
        onSurfaceVariant = tone("#595959", "#A6A6A6"),
        surfaceContainerLowest = tone("#FFFFFF", "#101010"), surfaceContainerLow = tone("#F3F3F3", "#222222"),
        surfaceContainer = tone("#ECECEC", "#282828"), surfaceVariant = tone("#ECECEC", "#282828"),
        surfaceContainerHigh = tone("#E6E6E6", "#2F2F2F"), surfaceContainerHighest = tone("#DFDFDF", "#363636"),
        outline = tone("#777777", "#8C8C8C"), outlineVariant = tone("#B3B3B3", "#5E5E5E"),
    )
}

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

/** Bridge Theta's active Material ColorScheme (brand, dynamic, or plugin) into MiuixTheme. */
internal fun miuixColorsFrom(colors: ColorScheme, dark: Boolean): MiuixColors {
    val cardSurface = if (dark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    return if (dark) {
        miuixDarkColorScheme(
            primary = colors.primary,
            onPrimary = colors.onPrimary,
            primaryVariant = colors.primary,
            primaryContainer = colors.primaryContainer,
            onPrimaryContainer = colors.onPrimaryContainer,
            error = colors.error,
            onError = colors.onError,
            errorContainer = colors.errorContainer,
            onErrorContainer = colors.onErrorContainer,
            tertiaryContainer = colors.primaryContainer,
            onTertiaryContainer = colors.onPrimaryContainer,
            background = cardSurface,
            onBackground = colors.onSurface,
            onBackgroundVariant = colors.onSurfaceVariant,
            surface = colors.surface,
            onSurface = colors.onSurface,
            surfaceVariant = cardSurface,
            onSurfaceSecondary = colors.onSurface.copy(alpha = 0.88f),
            onSurfaceVariantSummary = colors.onSurface.copy(alpha = 0.65f),
            onSurfaceVariantActions = colors.onSurface.copy(alpha = 0.48f),
            surfaceContainer = cardSurface,
            onSurfaceContainer = colors.onSurface,
            onSurfaceContainerVariant = colors.onSurfaceVariant,
            surfaceContainerHigh = colors.surfaceContainerHigh,
            onSurfaceContainerHigh = colors.onSurfaceVariant,
            surfaceContainerHighest = colors.surfaceContainerHighest,
            onSurfaceContainerHighest = colors.onSurface,
            outline = colors.outline,
            dividerLine = colors.outlineVariant.copy(alpha = 0.22f),
        )
    } else {
        miuixLightColorScheme(
            primary = colors.primary,
            onPrimary = colors.onPrimary,
            primaryVariant = colors.primary,
            primaryContainer = colors.primaryContainer,
            onPrimaryContainer = colors.onPrimaryContainer,
            error = colors.error,
            onError = colors.onError,
            errorContainer = colors.errorContainer,
            onErrorContainer = colors.onErrorContainer,
            tertiaryContainer = colors.primaryContainer,
            onTertiaryContainer = colors.onPrimaryContainer,
            background = cardSurface,
            onBackground = colors.onSurface,
            onBackgroundVariant = colors.onSurfaceVariant,
            surface = colors.surface,
            onSurface = colors.onSurface,
            surfaceVariant = cardSurface,
            onSurfaceSecondary = colors.onSurface.copy(alpha = 0.86f),
            onSurfaceVariantSummary = colors.onSurface.copy(alpha = 0.56f),
            onSurfaceVariantActions = colors.onSurface.copy(alpha = 0.44f),
            surfaceContainer = cardSurface,
            onSurfaceContainer = colors.onSurface,
            onSurfaceContainerVariant = colors.onSurfaceVariant,
            surfaceContainerHigh = colors.surfaceContainerHigh,
            onSurfaceContainerHigh = colors.onSurfaceVariant,
            surfaceContainerHighest = colors.surfaceContainerHighest,
            onSurfaceContainerHighest = colors.onSurface,
            outline = colors.outline,
            dividerLine = colors.outlineVariant.copy(alpha = 0.16f),
        )
    }
}

// Miuix 0.9.4's squircle AGSL uses `layout(color)`, which Android 13 (API 33) rejects.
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

/** Refined per-section accent tints for Settings Hub category icons in Hyper mode. */
internal fun settingsCategoryTint(index: Int, dark: Boolean): Color {
    val light = arrayOf(
        "#2563EB", // Models & Agent — Cobalt
        "#059669", // Tools — Emerald
        "#D97706", // Safety — Amber
        "#4F46E5", // Device — Indigo
        "#7C3AED", // Preferences — Violet
        "#0891B2", // Data — Cyan
        "#475569", // About — Slate
    )
    val night = arrayOf(
        "#70A5FF",
        "#5CD6A3",
        "#FBBF24",
        "#93A4FF",
        "#B69CFF",
        "#5AD1E8",
        "#94A3B8",
    )
    val palette = if (dark) night else light
    return brandColor(palette[index.mod(palette.size)])
}

internal fun thetaTokens(colors: ColorScheme): ThetaThemeTokens {
    val isDark = colors.surface.luminance() < 0.5f
    val elevated = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    return ThetaThemeTokens(
        canvas = colors.background,
        userBubbleContainer = colors.primaryContainer,
        onUserBubble = colors.onPrimaryContainer,
        composerContainer = elevated,
        brandAccent = brandColor("#FFC94D"),
        assistantText = colors.onSurface,
        capsuleContainer = colors.surfaceContainerLow,
        onCapsule = colors.onSurfaceVariant,
    )
}
