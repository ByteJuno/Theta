package io.github.bytejuno.thetacore.chat.markdown

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.ui.theme.EditorialLineHeightStyle
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace

/** Android's system sans keeps CJK fallback and the user's device typeface.
 * Use the same metrics in prompts, streaming text and completed replies. */
internal fun TextStyle.chatBodyStyle() = copy(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Normal,
    fontSize = 16.sp,
    lineHeight = 26.4.sp,
    letterSpacing = 0.sp,
    lineHeightStyle = EditorialLineHeightStyle,
)

internal enum class MarkdownTone { Answer, Thinking }

@Immutable
internal class ThetaMarkdownStyle(
    val tone: MarkdownTone,
    val isDark: Boolean,
    val body: TextStyle,
    private val headings: List<TextStyle>,
    val code: TextStyle,
    val tableHeader: TextStyle,
    val tableBody: TextStyle,
    val strongInk: Color,
    val bodyInk: Color,
    val quoteInk: Color,
    val secondaryInk: Color,
    val markerInk: Color,
    val ruleColor: Color,
    val borderColor: Color,
    val quoteBarColor: Color,
    val codeBackground: Color,
    val codeHeaderBackground: Color,
    val inlineCodeBackground: Color,
    val tableHeaderBackground: Color,
    val tableStripeBackground: Color,
    val linkColor: Color,
) {
    fun heading(level: Int): TextStyle = headings[(level - 1).coerceIn(0, headings.lastIndex)]

    fun inlineCodeSpan(): SpanStyle = SpanStyle(
        fontFamily = ThetaMonospace,
        fontSize = if (tone == MarkdownTone.Answer) 14.sp else 12.5.sp,
        letterSpacing = 0.sp,
        background = inlineCodeBackground,
        color = strongInk,
    )

    fun boldSpan(): SpanStyle = SpanStyle(
        fontWeight = FontWeight.Bold,
        color = strongInk,
    )

    fun quoted(): ThetaMarkdownStyle = ThetaMarkdownStyle(
        tone = tone,
        isDark = isDark,
        body = body.copy(color = quoteInk),
        headings = headings.map { it.copy(color = strongInk) },
        code = code,
        tableHeader = tableHeader,
        tableBody = tableBody.copy(color = quoteInk),
        strongInk = strongInk,
        bodyInk = quoteInk,
        quoteInk = quoteInk,
        secondaryInk = secondaryInk,
        markerInk = markerInk,
        ruleColor = ruleColor,
        borderColor = borderColor,
        quoteBarColor = quoteBarColor,
        codeBackground = codeBackground,
        codeHeaderBackground = codeHeaderBackground,
        inlineCodeBackground = inlineCodeBackground,
        tableHeaderBackground = tableHeaderBackground,
        tableStripeBackground = tableStripeBackground,
        linkColor = linkColor,
    )
}

internal fun resolveThetaMarkdownStyle(
    tone: MarkdownTone,
    surface: Color,
    onSurface: Color,
    surfaceContainerLow: Color,
    surfaceContainerLowest: Color,
    primary: Color,
    baseBody: TextStyle,
    baseLabel: TextStyle,
): ThetaMarkdownStyle {
    val answer = tone == MarkdownTone.Answer
    val isDark = surface.luminance() < 0.5f
    val ink = onSurface.copy(alpha = 1f)
    // Five-tier ink density derived from normalized pure ink.
    val strongInk = ink.copy(alpha = if (answer) 0.95f else if (isDark) 0.80f else 0.74f)
    val bodyInk = ink.copy(alpha = if (answer) (if (isDark) 0.90f else 0.92f) else (if (isDark) 0.74f else 0.68f))
    val quoteInk = ink.copy(alpha = if (answer) (if (isDark) 0.80f else 0.76f) else (if (isDark) 0.62f else 0.52f))
    val secondaryInk = ink.copy(alpha = if (answer) (if (isDark) 0.65f else 0.52f) else (if (isDark) 0.54f else 0.44f))
    val markerInk = ink.copy(alpha = if (answer) (if (isDark) 0.54f else 0.44f) else (if (isDark) 0.48f else 0.40f))

    val prose = baseBody.chatBodyStyle().copy(color = bodyInk)
    val body = if (answer) prose else prose.copy(fontSize = 14.sp, lineHeight = 22.sp)
    // Chinese sans-serif glyphs render SemiBold very close to Regular; Bold pulls clear hierarchy.
    val headings = if (answer) {
        listOf(
            body.copy(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp, color = strongInk),
            body.copy(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.1).sp, color = strongInk),
            body.copy(fontSize = 16.5.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = TextUnit.Unspecified, color = strongInk),
            body.copy(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = TextUnit.Unspecified, color = strongInk),
        )
    } else {
        listOf(
            body.copy(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, letterSpacing = TextUnit.Unspecified, color = strongInk),
            body.copy(fontSize = 13.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, letterSpacing = TextUnit.Unspecified, color = strongInk),
        )
    }
    val code = baseBody.copy(
        fontFamily = ThetaMonospace,
        fontSize = 13.sp,
        lineHeight = 20.2.sp,
        letterSpacing = 0.sp,
        color = bodyInk,
        lineHeightStyle = EditorialLineHeightStyle,
    )
    val tableHeader = baseLabel.copy(
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Bold,
        color = strongInk,
        lineHeightStyle = EditorialLineHeightStyle,
    )
    val tableBody = prose.copy(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        color = bodyInk,
        lineHeightStyle = EditorialLineHeightStyle,
    )
    return ThetaMarkdownStyle(
        tone = tone,
        isDark = isDark,
        body = body,
        headings = headings,
        code = code,
        tableHeader = tableHeader,
        tableBody = tableBody,
        strongInk = strongInk,
        bodyInk = bodyInk,
        quoteInk = quoteInk,
        secondaryInk = secondaryInk,
        markerInk = markerInk,
        ruleColor = ink.copy(alpha = if (isDark) 0.14f else 0.10f),
        borderColor = ink.copy(alpha = if (isDark) 0.12f else 0.08f),
        quoteBarColor = primary.copy(alpha = 0.55f),
        codeBackground = if (isDark) surfaceContainerLow else surfaceContainerLowest,
        codeHeaderBackground = ink.copy(alpha = if (isDark) 0.06f else 0.035f),
        inlineCodeBackground = ink.copy(alpha = if (isDark) 0.10f else 0.06f),
        tableHeaderBackground = ink.copy(alpha = if (isDark) 0.07f else 0.04f),
        tableStripeBackground = ink.copy(alpha = if (isDark) 0.035f else 0.02f),
        linkColor = primary,
    )
}

@Composable
internal fun rememberThetaMarkdownStyle(tone: MarkdownTone = MarkdownTone.Answer): ThetaMarkdownStyle {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val surface = colors.surface
    val onSurface = colors.onSurface
    val surfaceContainerLow = colors.surfaceContainerLow
    val surfaceContainerLowest = colors.surfaceContainerLowest
    val primary = colors.primary
    val baseBody = typography.bodyLarge
    val baseLabel = typography.labelLarge
    return remember(tone, surface, onSurface, surfaceContainerLow, surfaceContainerLowest, primary, baseBody, baseLabel) {
        resolveThetaMarkdownStyle(
            tone = tone,
            surface = surface,
            onSurface = onSurface,
            surfaceContainerLow = surfaceContainerLow,
            surfaceContainerLowest = surfaceContainerLowest,
            primary = primary,
            baseBody = baseBody,
            baseLabel = baseLabel,
        )
    }
}
