package io.github.bytejuno.thetacore.chat.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.MessageTextSize
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import top.yukonga.miuix.kmp.squircle.squircleSurface
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

internal fun openMarkdownLink(context: Context, url: String, error: String) {
    val safe = safeMarkdownUrl(url)
    val opened = safe != null && runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, safe.toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!opened) Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
}

/** Keep the last completed parse visible while a conflated background parse catches up. */
@Composable
internal fun MarkdownText(text: String, onParsed: ((MarkdownDocument) -> Unit)? = null) {
    val latest by rememberUpdatedState(text)
    val parsed by produceState<MarkdownDocument?>(null) {
        snapshotFlow { latest }.conflate().collect { source ->
            withFrameNanos { }
            value = withContext(Dispatchers.Default) { MarkdownParser.parse(source) }
        }
    }
    val document = parsed?.takeIf { text.startsWith(it.source) }
        ?: remember(text) { plainMarkdownDocument(text) }
    if (onParsed != null && parsed?.source == text) {
        LaunchedEffect(document) { onParsed(document) }
    }
    val strings = uiStrings()
    SelectionContainer {
        Column(Modifier.fillMaxWidth()) {
            if (parsed?.plainFallback == true && document == parsed) {
                Text(strings.get(R.string.markdown_large_message), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp))
            }
            MessageTextSize { MarkdownBlocks(document.blocks) }
        }
    }
}

@Composable
private fun MarkdownBlocks(blocks: List<MarkdownBlock>, depth: Int = 0) {
    val colors = MaterialTheme.colorScheme
    blocks.forEachIndexed { index, block ->
        val prev = blocks.getOrNull(index - 1)
        val topSpacing = when {
            index == 0 -> 0.dp
            depth > 0 -> 6.dp
            block is MarkdownBlock.ListEntry && prev is MarkdownBlock.ListEntry -> 4.dp
            block is MarkdownBlock.Paragraph && block.heading > 0 -> if (block.heading <= 2) 14.dp else 10.dp
            else -> 10.dp
        }
        if (topSpacing > 0.dp) Spacer(Modifier.height(topSpacing))
        when (block) {
            is MarkdownBlock.Paragraph -> MarkdownParagraph(block)
            is MarkdownBlock.Code -> io.github.bytejuno.thetacore.chat.ChatCodeBlockCard(block)
            is MarkdownBlock.Math -> LatexRenderer(block.source, display = true)
            is MarkdownBlock.Table -> MarkdownTable(block)
            is MarkdownBlock.Quote -> MarkdownCard {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(colors.primary.copy(alpha = 0.65f)))
                    Column(Modifier.weight(1f).padding(horizontal = if (depth < 4) 12.dp else 4.dp, vertical = 10.dp)) {
                        MarkdownBlocks(block.blocks, depth + 1)
                    }
                }
            }
            is MarkdownBlock.ListEntry -> Row(
                Modifier.fillMaxWidth().padding(start = if (depth == 0) 2.dp else 0.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (depth < 4) Text(block.marker, Modifier.widthIn(min = 20.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp), color = colors.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    if (depth >= 4) Text(block.marker, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    MarkdownBlocks(block.blocks, depth + 1)
                }
            }
            MarkdownBlock.Rule -> io.github.bytejuno.thetacore.ui.theme.ThetaDivider(Modifier.padding(vertical = 8.dp), color = colors.outlineVariant.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun rememberMarkdownAnnotatedString(runs: List<MarkdownRun>): AnnotatedString {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val strings = uiStrings()
    val error = strings.get(R.string.markdown_link_failed)
    return remember(runs, colors, error, context) {
        buildAnnotatedString {
            runs.forEach { run ->
                val style = SpanStyle(
                    fontWeight = if (run.style.bold) FontWeight.SemiBold else null,
                    fontStyle = if (run.style.italic) FontStyle.Italic else null,
                    fontFamily = if (run.style.code) FontFamily.Monospace else null,
                    fontSize = if (run.style.code) 13.5.sp else androidx.compose.ui.unit.TextUnit.Unspecified,
                    background = if (run.style.code) colors.surfaceContainerHighest.copy(alpha = 0.72f) else Color.Unspecified,
                    color = if (run.style.code) colors.onSurface else Color.Unspecified,
                    textDecoration = if (run.style.strike) TextDecoration.LineThrough else null,
                )
                withStyle(style) {
                    val url = run.style.link
                    if (url == null) append(run.text)
                    else withLink(LinkAnnotation.Url(url,
                        TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)),
                        linkInteractionListener = {
                            openMarkdownLink(context, url, error)
                        })) { append(run.text) }
                }
            }
        }
    }
}

@Composable
private fun MarkdownParagraph(block: MarkdownBlock.Paragraph) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val textColor = when {
        block.heading > 0 -> colors.onSurface
        isDark -> colors.onSurface.copy(alpha = 0.91f)
        else -> colors.onSurface
    }
    val modifier = if (block.heading > 0) Modifier.semantics { heading() } else Modifier
    val style = when (block.heading) {
        1 -> MaterialTheme.typography.headlineSmall
        2 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
        3 -> MaterialTheme.typography.titleMedium
        4, 5, 6 -> MaterialTheme.typography.titleSmall
        else -> MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp)
    }
    if (block.runs.none { it.latex != null }) {
        val content = rememberMarkdownAnnotatedString(block.runs)
        Text(content, modifier = modifier, color = textColor, style = style)
    } else {
        FlowRow(
            modifier = modifier.fillMaxWidth(),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            block.runs.forEach { run ->
                val latex = run.latex
                if (latex != null) LatexRenderer(latex, display = false)
                else if (run.text.isNotEmpty()) {
                    Text(rememberMarkdownAnnotatedString(listOf(run)), color = textColor, style = style)
                }
            }
        }
    }
}

private fun estimateVisualChars(cell: MarkdownTableCell): Float {
    var units = 0f
    cell.runs.forEach { run ->
        run.text.forEach { ch ->
            units += if (ch.code > 0x2E80) 1.85f else 1f
        }
    }
    return units
}

private fun tableColumnWidths(block: MarkdownBlock.Table): List<Dp> {
    val count = maxOf(block.headers.size, block.rows.maxOfOrNull { it.size } ?: 0)
    if (count == 0) return emptyList()
    return List(count) { col ->
        var maxUnits = block.headers.getOrNull(col)?.let(::estimateVisualChars) ?: 0f
        block.rows.forEach { row ->
            val u = row.getOrNull(col)?.let(::estimateVisualChars) ?: 0f
            if (u > maxUnits) maxUnits = u
        }
        val maxColDp = if (count == 2) 232 else 210
        val minColDp = if (count == 2) 84 else 88
        (maxUnits * 8.5f + 24f).toInt().coerceIn(minColDp, maxColDp).dp
    }
}

@Composable
private fun MarkdownTable(block: MarkdownBlock.Table) {
    val widths = remember(block) { tableColumnWidths(block) }
    if (widths.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val totalWidth = widths.fold(0.dp) { acc, w -> acc + w }
    val bodyColor = if (isDark) colors.onSurface.copy(alpha = 0.91f) else colors.onSurface
    MarkdownCard {
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            if (block.headers.isNotEmpty()) {
                Row(
                    Modifier.width(totalWidth)
                        .background(colors.surfaceContainerHigh.copy(alpha = 0.65f)),
                ) {
                    widths.forEachIndexed { col, width ->
                        val cell = block.headers.getOrNull(col)
                        Box(Modifier.width(width).padding(horizontal = 12.dp, vertical = 10.dp)) {
                            if (cell != null) {
                                Text(
                                    rememberMarkdownAnnotatedString(cell.runs),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                    textAlign = cell.alignment.toTextAlign(),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
                io.github.bytejuno.thetacore.ui.theme.ThetaDivider(Modifier.width(totalWidth), color = colors.outlineVariant.copy(alpha = 0.7f))
            }
            block.rows.forEachIndexed { rowIndex, row ->
                if (rowIndex > 0) {
                    io.github.bytejuno.thetacore.ui.theme.ThetaDivider(Modifier.width(totalWidth), color = colors.outlineVariant.copy(alpha = 0.45f))
                }
                Row(
                    Modifier.width(totalWidth)
                        .background(if (rowIndex % 2 == 1) colors.surfaceContainer.copy(alpha = if (isDark) 0.5f else 0.55f) else Color.Transparent),
                ) {
                    widths.forEachIndexed { col, width ->
                        val cell = row.getOrNull(col)
                        Box(Modifier.width(width).padding(horizontal = 12.dp, vertical = 10.dp)) {
                            if (cell != null) {
                                Text(
                                    rememberMarkdownAnnotatedString(cell.runs),
                                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
                                    color = bodyColor,
                                    textAlign = cell.alignment.toTextAlign(),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownCard(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val background = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(Modifier.fillMaxWidth().squircleSurface(color = background, cornerRadius = thetaCorner(Corner.TILE))) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface) { content() }
            }
        }
    } else Surface(Modifier.fillMaxWidth(), color = background, shape = thetaShape(Corner.TILE),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)), content = content)
}

private fun TableColumnAlignment.toTextAlign(): TextAlign = when (this) {
    TableColumnAlignment.LEFT -> TextAlign.Start
    TableColumnAlignment.CENTER -> TextAlign.Center
    TableColumnAlignment.RIGHT -> TextAlign.End
}
