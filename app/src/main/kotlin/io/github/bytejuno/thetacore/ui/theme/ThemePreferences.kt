package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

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
    surfaceContainerLowest = brandColor("#14171F"),
    surfaceContainerLow = brandColor("#181B24"),
    surfaceContainer = brandColor("#1E222D"),
    surfaceContainerHigh = brandColor("#252A37"),
    surfaceContainerHighest = brandColor("#2E3444"),
    outline = brandColor("#636D82"),
    outlineVariant = brandColor("#2A3040"),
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
    background = brandColor("#F7F8FA"),
    onBackground = brandColor("#111827"),
    surface = brandColor("#F7F8FA"),
    onSurface = brandColor("#111827"),
    surfaceVariant = brandColor("#ECEFF5"),
    onSurfaceVariant = brandColor("#4B5568"),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = brandColor("#F2F4F8"),
    surfaceContainer = brandColor("#ECEFF5"),
    surfaceContainerHigh = brandColor("#E4E8F1"),
    surfaceContainerHighest = brandColor("#DCE1EC"),
    outline = brandColor("#7A8599"),
    outlineVariant = brandColor("#E2E6EF"),
)

internal fun thetaTokens(colors: ColorScheme): ThetaThemeTokens {
    val isDark = colors.surface.luminance() < 0.5f
    val elevated = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    return ThetaThemeTokens(
        canvas = colors.surface,
        userBubbleContainer = colors.primaryContainer,
        onUserBubble = colors.onPrimaryContainer,
        composerContainer = elevated,
        brandAccent = brandColor("#FFC94D"),
        assistantText = colors.onSurface,
        capsuleContainer = colors.surfaceContainerLow,
        onCapsule = colors.onSurfaceVariant,
    )
}
