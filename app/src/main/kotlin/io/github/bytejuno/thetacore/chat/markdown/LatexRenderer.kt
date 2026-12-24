package io.github.bytejuno.thetacore.chat.markdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun LatexRenderer(source: String, display: Boolean) {
    val context = LocalContext.current
    val strings = uiStrings()
    val copied = strings.get(R.string.markdown_math_copied)
    val ast = remember(source) { LatexParser.parse(source) }
    val copy = { context.copyLatex(source, copied) }
    if (display) {
        val colors = MaterialTheme.colorScheme
        val tokens = LocalThetaThemeTokens.current
        val isDark = colors.surface.luminance() < 0.5f
        val background = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
        val content: @Composable () -> Unit = {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LatexNodeView(ast, display = true)
                }
                ThetaTextButton(onClick = copy) {
                    Text(strings.get(R.string.markdown_math_copy), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (tokens.hyper) {
            WithSafeSquircle {
                Box(Modifier.fillMaxWidth().squircleSurface(color = background, cornerRadius = thetaCorner(Corner.TILE))) {
                    CompositionLocalProvider(LocalContentColor provides colors.onSurface) { content() }
                }
            }
        } else {
            Surface(
                Modifier.fillMaxWidth(),
                color = background,
                shape = thetaShape(Corner.TILE),
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
                content = content,
            )
        }
    } else {
        Row(
            Modifier.clickable(onClick = copy).padding(horizontal = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LatexNodeView(ast, display = false)
        }
    }
}

@Composable
private fun LatexNodeView(node: LatexNode, display: Boolean) {
    val size = if (display) 20.sp else 16.sp
    val color = MaterialTheme.colorScheme.onSurface
    when (node) {
        is LatexNode.Row -> Row(verticalAlignment = Alignment.CenterVertically) {
            node.children.forEach { LatexNodeView(it, display) }
        }
        is LatexNode.Symbol -> if (node.value.isNotEmpty()) {
            Text(
                node.value,
                fontSize = size,
                fontFamily = if (node.textMode || node.font == LATEX_FONT_ROMAN) FontFamily.Default else FontFamily.Serif,
                fontWeight = if (node.font == LATEX_FONT_BOLD) FontWeight.Bold else null,
                color = color,
            )
        }
        is LatexNode.Fraction -> Column(
            Modifier.width(IntrinsicSize.Max).padding(horizontal = 3.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            LatexNodeView(node.numerator, display = false)
            Box(Modifier.fillMaxWidth().height(1.dp).background(color))
            LatexNodeView(node.denominator, display = false)
        }
        is LatexNode.Root -> Row(verticalAlignment = Alignment.CenterVertically) {
            if (node.index != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Box(Modifier.offset(y = 2.dp)) { LatexNodeView(node.index, display = false) }
                    Text(latexRootGlyph(), fontSize = size, color = color)
                }
            } else {
                Text(latexRootGlyph(), fontSize = size, color = color)
            }
            Column(Modifier.width(IntrinsicSize.Max)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(color))
                LatexNodeView(node.body, display)
            }
        }
        is LatexNode.Script -> Row(verticalAlignment = Alignment.CenterVertically) {
            LatexNodeView(node.base, display)
            if (node.subscript != null || node.superscript != null) {
                Column(verticalArrangement = Arrangement.Center) {
                    node.superscript?.let { Box(Modifier.offset(y = (-2).dp)) { LatexNodeView(it, display = false) } }
                    node.subscript?.let { Box(Modifier.offset(y = 2.dp)) { LatexNodeView(it, display = false) } }
                }
            }
        }
        is LatexNode.Accent -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                LATEX_ACCENT_GLYPHS[node.kind] ?: latexAccentDefault(),
                fontSize = if (display) 14.sp else 11.sp,
                lineHeight = if (display) 14.sp else 11.sp,
                color = color,
            )
            LatexNodeView(node.body, display)
        }
        is LatexNode.Environment -> LatexEnvironmentView(node, display)
    }
}

@Composable
private fun LatexEnvironmentView(node: LatexNode.Environment, display: Boolean) {
    val rows = node.rows
    val columnCount = rows.maxOfOrNull { it.size } ?: 0
    val delimiters = LATEX_ENVIRONMENT_DELIMITERS[node.name]
    val left = delimiters?.first ?: String()
    val right = delimiters?.second ?: String()
    val color = MaterialTheme.colorScheme.onSurface
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (left.isNotEmpty()) Text(left, fontSize = if (display) 32.sp else 24.sp, color = color)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            rows.forEach { row ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    repeat(columnCount) { column ->
                        Box(
                            Modifier.widthIn(min = 20.dp).padding(horizontal = 3.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            row.getOrNull(column)?.let { LatexNodeView(it, display) }
                        }
                    }
                }
            }
        }
        if (right.isNotEmpty()) Text(right, fontSize = if (display) 32.sp else 24.sp, color = color)
    }
}
