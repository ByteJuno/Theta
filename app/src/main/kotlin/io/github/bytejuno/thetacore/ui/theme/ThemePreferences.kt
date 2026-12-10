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
    val canvas = tone("#F5F6F8", "#000000")
    val text = tone("#111111", "#F5F5F5")
    return thetaBrandScheme(dark).copy(
        primary = tone("#0B57D0", "#87BAFF"), onPrimary = tone("#FFFFFF", "#001E4D"),
        primaryContainer = tone("#E3EEFF", "#143266"), onPrimaryContainer = tone("#0A3685", "#DCEAFF"),
        background = canvas, surface = canvas, onBackground = text, onSurface = text,
        onSurfaceVariant = tone("#595959", "#A3A3A3"),
        surfaceContainerLowest = tone("#FFFFFF", "#151515"), surfaceContainerLow = tone("#F3F3F3", "#1D1D1D"),
        surfaceContainer = tone("#EFEFEF", "#242424"), surfaceVariant = tone("#EFEFEF", "#242424"),
        surfaceContainerHigh = tone("#EAEAEA", "#2A2A2A"), surfaceContainerHighest = tone("#E5E5E5", "#303030"),
        outline = tone("#777777", "#929292"), outlineVariant = tone("#B1B1B1", "#535353"),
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
            onSurfaceSecondary = colors.onSurface.copy(alpha = 0.8f),
            onSurfaceVariantSummary = colors.onSurfaceVariant,
            onSurfaceVariantActions = colors.onSurfaceVariant.copy(alpha = 0.72f),
            surfaceContainer = cardSurface,
            onSurfaceContainer = colors.onSurface,
            onSurfaceContainerVariant = colors.onSurfaceVariant,
            surfaceContainerHigh = colors.surfaceContainerHigh,
            onSurfaceContainerHigh = colors.onSurfaceVariant,
            surfaceContainerHighest = colors.surfaceContainerHighest,
            onSurfaceContainerHighest = colors.onSurface,
            outline = colors.outline,
            dividerLine = colors.outlineVariant.copy(alpha = 0.48f),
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
            onSurfaceSecondary = colors.onSurface.copy(alpha = 0.8f),
            onSurfaceVariantSummary = colors.onSurfaceVariant,
            onSurfaceVariantActions = colors.onSurfaceVariant.copy(alpha = 0.72f),
            surfaceContainer = cardSurface,
            onSurfaceContainer = colors.onSurface,
            onSurfaceContainerVariant = colors.onSurfaceVariant,
            surfaceContainerHigh = colors.surfaceContainerHigh,
            onSurfaceContainerHigh = colors.onSurfaceVariant,
            surfaceContainerHighest = colors.surfaceContainerHighest,
            onSurfaceContainerHighest = colors.onSurface,
            outline = colors.outline,
            dividerLine = colors.outlineVariant.copy(alpha = 0.32f),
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
    val fallback = brandColor(if (dark) "#226CE8" else "#1466EA")
    if (!dynamic) return fallback to Color.White

    val primary = colors.primary.convert(ColorSpaces.Srgb)
    val red = primary.red
    val green = primary.green
    val blue = primary.blue
    val maximum = maxOf(red, green, blue)
    val minimum = minOf(red, green, blue)
    val chroma = maximum - minimum
    val hue = when {
        chroma == 0f -> 0f
        maximum == red -> 60f * (((green - blue) / chroma) % 6f)
        maximum == green -> 60f * (((blue - red) / chroma) + 2f)
        else -> 60f * (((red - green) / chroma) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    val hsv = floatArrayOf(hue, if (maximum == 0f) 0f else chroma / maximum, maximum)
    if (hsv[1] < 0.5f) return fallback to Color.White

    hsv[1] = hsv[1].coerceAtLeast(0.62f)
    fun hsvColor(value: Float): Color {
        val chroma = value * hsv[1]
        val x = chroma * (1f - kotlin.math.abs((hsv[0] / 60f) % 2f - 1f))
        val (r, g, b) = when {
            hsv[0] < 60f -> Triple(chroma, x, 0f)
            hsv[0] < 120f -> Triple(x, chroma, 0f)
            hsv[0] < 180f -> Triple(0f, chroma, x)
            hsv[0] < 240f -> Triple(0f, x, chroma)
            hsv[0] < 300f -> Triple(x, 0f, chroma)
            else -> Triple(chroma, 0f, x)
        }
        val offset = value - chroma
        return Color(r + offset, g + offset, b + offset)
    }
    var candidate = hsvColor(hsv[2])
    if (themeContrast(Color.White, candidate) < 4.5) {
        var low = 0f
        var high = hsv[2]
        repeat(18) {
            val value = (low + high) / 2f
            val test = hsvColor(value)
            if (themeContrast(Color.White, test) >= 4.5) low = value else high = value
        }
        candidate = hsvColor(low)
    }
    return (if (themeContrast(Color.White, candidate) >= 4.5) candidate else fallback) to Color.White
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
