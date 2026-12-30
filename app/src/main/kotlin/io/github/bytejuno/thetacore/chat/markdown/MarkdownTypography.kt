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
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.ui.theme.EditorialLineHeightStyle
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import io.github.bytejuno.thetacore.ui.theme.tabularNums

/** Android's system sans keeps CJK fallback and the user's device typeface.
 * Use the same metrics in prompts, streaming text and completed replies. */
internal fun TextStyle.chatBodyStyle() = copy(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Normal,
    fontSize = 16.sp,
    lineHeight = 26.4.sp,
    letterSpacing = 0.sp,
    lineHeightStyle = EditorialLineHeightStyle,
    lineBreak = LineBreak.Paragraph,
)

internal fun TextStyle.chatStepStyle() = copy(
    fontFamily = FontFamily.SansSerif,
    fontSize = 14.sp,
    lineHeight = 21.7.sp,
    fontWeight = FontWeight.Normal,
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
        fontSize = 0.875.em,
        letterSpacing = 0.sp,
        color = strongInk,
    )

    fun boldSpan(): SpanStyle = SpanStyle(
        fontWeight = FontWeight.SemiBold,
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
    val strongInk = if (answer) ink else ink.copy(alpha = 0.86f)
    val bodyInk = ink.copy(alpha = if (answer) 0.94f else 0.76f)
    val quoteInk = ink.copy(alpha = if (answer) 0.78f else 0.70f)
    val secondaryInk = ink.copy(alpha = if (answer) 0.70f else 0.66f)
    val markerInk = ink.copy(alpha = if (answer) 0.64f else 0.60f)

    val scale = if (answer) 1f else 0.9f
    val prose = baseBody.chatBodyStyle()
    val body = prose.copy(fontSize = prose.fontSize * scale, lineHeight = prose.lineHeight * scale, color = bodyInk)
    fun heading(size: Float, height: Float = 1.45f) = body.copy(
        lineBreak = LineBreak.Heading,
        fontSize = (size * scale).sp,
        lineHeight = (size * height * scale).sp,
        fontWeight = FontWeight.SemiBold,
        color = strongInk,
    )
    val headings = listOf(heading(20f, 1.4f), heading(18f, 1.4f), heading(16.5f), heading(16f), heading(15f), heading(15f))
    val code = baseBody.copy(
        fontFamily = ThetaMonospace,
        fontSize = (13f * scale).sp,
        lineHeight = (20.15f * scale).sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
        color = bodyInk,
        lineHeightStyle = EditorialLineHeightStyle,
    )
    val tableBody = baseLabel.chatStepStyle().tabularNums().copy(color = bodyInk)
    val tableHeader = tableBody.copy(fontWeight = FontWeight.SemiBold, color = strongInk)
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
        quoteBarColor = ink.copy(alpha = if (isDark) 0.30f else 0.22f),
        codeBackground = if (isDark) surfaceContainerLow else surfaceContainerLowest,
        codeHeaderBackground = ink.copy(alpha = if (isDark) 0.10f else 0.075f),
        inlineCodeBackground = ink.copy(alpha = if (isDark) 0.115f else 0.07f),
        tableHeaderBackground = ink.copy(alpha = if (isDark) 0.10f else 0.075f),
        tableStripeBackground = ink.copy(alpha = if (isDark) 0.055f else 0.035f),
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
