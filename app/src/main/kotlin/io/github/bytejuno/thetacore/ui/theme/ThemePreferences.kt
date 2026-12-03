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
    surfaceContainerLow = brandColor("#1B1F29"),
    surfaceContainer = brandColor("#1E222D"),
    surfaceContainerHigh = brandColor("#252A37"),
    surfaceContainerHighest = brandColor("#2E3444"),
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
    background = brandColor("#F7F8FA"),
    onBackground = brandColor("#111827"),
    surface = brandColor("#F7F8FA"),
    onSurface = brandColor("#111827"),
    surfaceVariant = brandColor("#ECEFF5"),
    onSurfaceVariant = brandColor("#4B5568"),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = brandColor("#EEF1F6"),
    surfaceContainer = brandColor("#ECEFF5"),
    surfaceContainerHigh = brandColor("#E4E8F1"),
    surfaceContainerHighest = brandColor("#DCE1EC"),
    outline = brandColor("#7A8599"),
    outlineVariant = brandColor("#ADB5C3"),
    errorContainer = brandColor("#FFE2DE"),
)

/** Keep the host error roles when changing only the built-in brand palette. */
internal fun hyperBrandScheme(dark: Boolean): ColorScheme {
    fun tone(light: String, night: String) = brandColor(if (dark) night else light)
    val canvas = tone("#F7F7F7", "#000000")
    val text = tone("#141414", "#F2F2F2")
    return thetaBrandScheme(dark).copy(
        primary = tone("#1657CC", "#87BAFF"), onPrimary = tone("#FFFFFF", "#001E4D"),
        primaryContainer = tone("#E3EEFF", "#143266"), onPrimaryContainer = tone("#0A3685", "#D8E8FF"),
        background = canvas, surface = canvas, onBackground = text, onSurface = text,
        onSurfaceVariant = tone("#595959", "#A3A3A3"),
        surfaceContainerLowest = tone("#FFFFFF", "#151515"), surfaceContainerLow = tone("#F3F3F3", "#1D1D1D"),
        surfaceContainer = tone("#EFEFEF", "#242424"), surfaceVariant = tone("#EFEFEF", "#242424"),
        surfaceContainerHigh = tone("#EAEAEA", "#2A2A2A"), surfaceContainerHighest = tone("#E5E5E5", "#303030"),
        outline = tone("#777777", "#929292"), outlineVariant = tone("#B1B1B1", "#535353"),
    )
}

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
