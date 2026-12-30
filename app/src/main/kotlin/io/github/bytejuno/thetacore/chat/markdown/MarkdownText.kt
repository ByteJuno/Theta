package io.github.bytejuno.thetacore.chat.markdown

import android.content.Context
import android.content.Intent
import android.icu.text.BreakIterator
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaDivider
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import io.github.bytejuno.thetacore.ui.theme.tabularNums
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.MessageTextSize
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.uiStrings
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.squircle.squircleSurface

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
internal fun MarkdownText(
    text: String,
    tone: MarkdownTone = MarkdownTone.Answer,
    selectable: Boolean = true,
    onParsed: ((MarkdownDocument) -> Unit)? = null,
) {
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
    val mdStyle = rememberThetaMarkdownStyle(tone)
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            if (parsed?.plainFallback == true && document == parsed) {
                Text(
                    strings.get(R.string.markdown_large_message),
                    style = MaterialTheme.typography.labelSmall,
                    color = mdStyle.secondaryInk,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            MessageTextSize { MarkdownBlocks(document.blocks, mdStyle) }
        }
    }
    if (selectable) SelectionContainer { content() } else content()
}

@Composable
private fun MarkdownBlocks(blocks: List<MarkdownBlock>, mdStyle: ThetaMarkdownStyle, depth: Int = 0) {
    var numberWidth = 0.dp
    blocks.forEachIndexed { index, block ->
        val prev = blocks.getOrNull(index - 1)
        val topSpacing = when {
            index == 0 -> 0.dp
            block is MarkdownBlock.Rule || prev is MarkdownBlock.Rule -> 12.dp
            block is MarkdownBlock.Paragraph && block.heading > 0 -> if (depth == 0) 16.dp else 10.dp
            prev is MarkdownBlock.Paragraph && prev.heading > 0 -> 6.dp
            block is MarkdownBlock.ListEntry && prev is MarkdownBlock.ListEntry -> 3.dp
            depth > 0 -> 4.dp
            block is MarkdownBlock.ListEntry || prev is MarkdownBlock.ListEntry -> 8.dp
            else -> 12.dp
        }
        if (topSpacing > 0.dp) Spacer(Modifier.height(topSpacing))
        when (block) {
            is MarkdownBlock.Paragraph -> MarkdownParagraph(block, mdStyle)
            is MarkdownBlock.Code -> io.github.bytejuno.thetacore.chat.ChatCodeBlockCard(block, mdStyle)
            is MarkdownBlock.Math -> LatexRenderer(block.source, display = true)
            is MarkdownBlock.Table -> MarkdownTable(block, mdStyle)
            // Draw the rail after layout: quoted tables use BoxWithConstraints and cannot
            // answer intrinsic height queries. Nested quotes need no extra card chrome.
            is MarkdownBlock.Quote -> Column(Modifier.fillMaxWidth().drawBehind {
                val rail = 3.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - rail
                drawRoundRect(mdStyle.quoteBarColor, Offset(x, 0f), Size(rail, size.height), CornerRadius(rail / 2))
            }.padding(start = if (depth < 4) 14.dp else 6.dp, top = 3.dp, bottom = 3.dp)) {
                MarkdownBlocks(block.blocks, remember(mdStyle) { mdStyle.quoted() }, depth + 1)
            }
            is MarkdownBlock.ListEntry -> {
                // Measure once per numbered list. Tabular digits keep 9. and 10. on a shared edge.
                if (block.numbered && (prev !is MarkdownBlock.ListEntry || !prev.numbered)) {
                    var last = index
                    while ((blocks.getOrNull(last + 1) as? MarkdownBlock.ListEntry)?.numbered == true) last++
                    val marker = (blocks[last] as MarkdownBlock.ListEntry).marker
                    val measured = rememberTextMeasurer().measure(marker, mdStyle.body.tabularNums(), softWrap = false)
                    numberWidth = with(LocalDensity.current) { measured.size.width.toDp() }
                }
                val compactBullet = depth >= 4 && !block.numbered && block.checked == null
                val stacked = depth >= 4 && !compactBullet
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (compactBullet) 4.dp else 7.dp)) {
                    if (!stacked) ListMarker(block, mdStyle, numberWidth, compactBullet)
                    Column(Modifier.weight(1f)) {
                        if (stacked) ListMarker(block, mdStyle, 0.dp)
                        MarkdownBlocks(block.blocks, mdStyle, depth + 1)
                    }
                }
            }
            MarkdownBlock.Rule -> ThetaDivider(color = mdStyle.ruleColor)
        }
    }
}

private val MarkdownBlock.ListEntry.numbered get() = marker.endsWith('.')

@Composable
private fun ListMarker(block: MarkdownBlock.ListEntry, style: ThetaMarkdownStyle, numberWidth: Dp, compact: Boolean = false) {
    if (!block.numbered && block.checked == null) {
        val height = with(LocalDensity.current) { style.body.lineHeight.toDp() }
        Spacer(Modifier.size(if (compact) 6.dp else 14.dp, height).drawBehind { drawCircle(style.markerInk, 2.5.dp.toPx()) })
        return
    }
    val label = block.checked?.let { uiStrings().get(if (it) R.string.reply_task_checked else R.string.reply_task_unchecked) }
    val width = Modifier.widthIn(min = if (block.numbered) numberWidth else 14.dp)
    Text(block.marker, if (label == null) width else width.clearAndSetSemantics { contentDescription = label },
        style = style.body.tabularNums(), textAlign = TextAlign.End, softWrap = false,
        color = when (block.checked) {
            true -> MaterialTheme.colorScheme.primary
            false -> style.secondaryInk
            null -> style.markerInk
        })
}

@Composable
private fun rememberMarkdownAnnotatedString(runs: List<MarkdownRun>, mdStyle: ThetaMarkdownStyle): AnnotatedString {
    val context = LocalContext.current
    val strings = uiStrings()
    val error = strings.get(R.string.markdown_link_failed)
    return remember(runs, mdStyle, error, context) {
        buildAnnotatedString {
            runs.forEach { run ->
                val style = when {
                    run.style.code -> mdStyle.inlineCodeSpan()
                    run.style.bold -> mdStyle.boldSpan()
                    else -> SpanStyle()
                }.copy(
                    fontStyle = if (run.style.italic) FontStyle.Italic else null,
                    textDecoration = if (run.style.strike) TextDecoration.LineThrough else null,
                )
                withStyle(style) {
                    val url = run.style.link
                    if (url == null) append(run.text)
                    else withLink(
                        LinkAnnotation.Url(
                            url,
                            TextLinkStyles(SpanStyle(color = mdStyle.linkColor, textDecoration = TextDecoration.Underline)),
                            linkInteractionListener = { openMarkdownLink(context, url, error) },
                        ),
                    ) { append(run.text) }
                }
            }
        }
    }
}

private val chineseSentenceEndings = setOf('。', '！', '？')

/** Keep a final Han character and its punctuation with the preceding phrase. */
@Composable
internal fun Modifier.keepChineseEnding(text: AnnotatedString, style: TextStyle): Modifier {
    val source = text.text
    if (source.length !in 10..80 || source.last() !in chineseSentenceEndings || '\n' in source ||
        (2..5).any { source[source.length - it] !in '\u4e00'..'\u9fff' }) return this
    val measurer = rememberTextMeasurer()
    return layout { measurable, constraints ->
        val width = constraints.maxWidth
        val em = style.fontSize.toPx()
        val target = if (constraints.hasBoundedWidth && width >= 10 * em) {
            val result = measurer.measure(text, style, constraints = constraints)
            if (result.lineCount in 2..3 && result.getLineStart(result.lineCount - 1) == source.length - 2) {
                // The unused space before a wrap varies with the font and punctuation.
                val suffix = source.length - 5
                val word = BreakIterator.getWordInstance(Locale.CHINESE).apply { setText(source) }.preceding(suffix + 1)
                val breakAt = if (word in (suffix - 2)..suffix) word else suffix
                val end = result.getBoundingBox(breakAt).center.x.toInt()
                val limit = end.coerceIn(constraints.minWidth, width)
                val adjusted = measurer.measure(text, style, constraints = constraints.copy(maxWidth = limit))
                if (adjusted.lineCount == result.lineCount) limit else width
            } else width
        } else width
        val child = measurable.measure(constraints.copy(maxWidth = target))
        layout(child.width, child.height) { child.placeRelative(0, 0) }
    }
}

/** Paint code behind the original text so links, selection and line wrapping keep their offsets. */
@Composable
private fun MarkdownProse(
    runs: List<MarkdownRun>,
    mdStyle: ThetaMarkdownStyle,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val text = rememberMarkdownAnnotatedString(runs, mdStyle)
    val prose = if (style == mdStyle.body) modifier.keepChineseEnding(text, style) else modifier
    if (runs.none { it.style.code }) {
        Text(text, prose, style = style)
        return
    }
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    Text(text, prose.drawWithCache {
        val result = layout
        val inset = 2.dp.toPx()
        val radius = CornerRadius(4.dp.toPx())
        val boxes = buildList {
            if (result == null) return@buildList
            for ((span, start, end) in text.spanStyles) {
                if (span.fontFamily != ThetaMonospace || start >= end) continue
                for (line in result.getLineForOffset(start)..result.getLineForOffset(end - 1)) {
                    val from = maxOf(start, result.getLineStart(line))
                    val to = minOf(end, result.getLineEnd(line))
                    if (from >= to) continue
                    val bounds = result.getPathForRange(from, to).getBounds()
                    val gap = (bounds.height * 0.11f)
                    add(androidx.compose.ui.geometry.Rect(bounds.left - inset, bounds.top + gap,
                        bounds.right + inset, bounds.bottom - gap))
                }
            }
        }
        onDrawBehind {
            for (box in boxes) drawRoundRect(mdStyle.inlineCodeBackground, box.topLeft, box.size, radius)
        }
    }, style = style, onTextLayout = { layout = it })
}

@Composable
private fun MarkdownParagraph(block: MarkdownBlock.Paragraph, mdStyle: ThetaMarkdownStyle) {
    val modifier = if (block.heading > 0) Modifier.semantics { heading() } else Modifier
    val style = if (block.heading > 0) mdStyle.heading(block.heading) else mdStyle.body
    if (block.runs.none { it.latex != null }) {
        MarkdownProse(block.runs, mdStyle, style, modifier)
    } else {
        FlowRow(
            modifier = modifier.fillMaxWidth(),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            block.runs.forEach { run ->
                val latex = run.latex
                if (latex != null) LatexRenderer(latex, display = false)
                else if (run.text.isNotEmpty()) {
                    MarkdownProse(listOf(run), mdStyle, style)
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

private fun tableColumnWidths(block: MarkdownBlock.Table, fontSize: Dp): List<Dp> {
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
        (fontSize * (maxUnits * 0.58f) + 24.dp).coerceIn(minColDp.dp, maxColDp.dp)
    }
}

/** Read the offset only while drawing, so sideways drags don't recompose the document. */
internal fun Modifier.markdownOverflow(state: ScrollState, color: Color, vertical: Boolean = false): Modifier = drawWithContent {
    drawContent()
    val overflow = state.maxValue
    val length = if (vertical) size.height else size.width
    if (overflow > 0 && overflow != Int.MAX_VALUE && length > 0f) {
        val thumb = (length * length / (length + overflow)).coerceAtLeast(16.dp.toPx()).coerceAtMost(length)
        val fraction = state.value.toFloat() / overflow
        val ltr = layoutDirection == LayoutDirection.Ltr
        val start = (length - thumb) * if (vertical || ltr) fraction else 1f - fraction
        val x = if (ltr) size.width - 3.dp.toPx() else 3.dp.toPx()
        val y = size.height - 3.dp.toPx()
        if (vertical) drawLine(color, Offset(x, start), Offset(x, start + thumb), 2.dp.toPx())
        else drawLine(color, Offset(start, y), Offset(start + thumb, y), 2.dp.toPx())
    }
}

@Composable
private fun MarkdownTable(block: MarkdownBlock.Table, mdStyle: ThetaMarkdownStyle) {
    val fontSize = with(LocalDensity.current) { mdStyle.tableBody.fontSize.toDp() }
    val widths = remember(block, fontSize) { tableColumnWidths(block, fontSize) }
    if (widths.isEmpty()) return
    val naturalWidth = widths.fold(0.dp) { acc, w -> acc + w }
    val background = if (mdStyle.isDark) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainerLowest
    MarkdownCard(background, mdStyle.borderColor) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Share surplus space across columns, but keep wide tables scrollable.
            val totalWidth = if (constraints.hasBoundedWidth) maxOf(maxWidth, naturalWidth) else naturalWidth
            val scroll = rememberScrollState()
            val wide = constraints.hasBoundedWidth && naturalWidth > maxWidth
            var reading by remember { mutableStateOf(false) }
            if (reading) TableReader(block, mdStyle) { reading = false }
            Column(Modifier.fillMaxWidth()) {
                if (wide) DisableSelection {
                    ThetaTextButton({ reading = true }, modifier = Modifier.align(Alignment.End)) {
                        Icon(painterResource(R.drawable.ic_quick_expand), null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(uiStrings().get(R.string.focus_open_table), style = MaterialTheme.typography.labelMedium)
                    }
                }
                TableGrid(block, mdStyle, widths, totalWidth, scroll)
            }
        }
    }
}

@Composable
private fun TableGrid(block: MarkdownBlock.Table, mdStyle: ThetaMarkdownStyle, widths: List<Dp>, totalWidth: Dp, scroll: ScrollState) {
    Column(Modifier.markdownOverflow(scroll, mdStyle.markerInk).horizontalScroll(scroll).semantics {
        collectionInfo = CollectionInfo(block.rows.size + if (block.headers.isEmpty()) 0 else 1, widths.size)
    }) {
        if (block.headers.isNotEmpty()) {
            Row(
                Modifier.width(totalWidth).background(mdStyle.tableHeaderBackground),
            ) {
                widths.forEachIndexed { col, width ->
                    val cell = block.headers.getOrNull(col)
                    Box(Modifier.weight(width.value).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        if (cell != null) {
                            MarkdownProse(
                                cell.runs, mdStyle,
                                mdStyle.tableHeader.copy(textAlign = cell.alignment.toTextAlign()),
                                Modifier.fillMaxWidth().semantics { heading() },
                            )
                        }
                    }
                }
            }
            ThetaDivider(Modifier.width(totalWidth), color = mdStyle.borderColor)
        }
        block.rows.forEachIndexed { rowIndex, row ->
            if (rowIndex > 0) {
                ThetaDivider(Modifier.width(totalWidth), color = mdStyle.borderColor.copy(alpha = mdStyle.borderColor.alpha * 0.7f))
            }
            Row(
                Modifier.width(totalWidth)
                    .background(if (rowIndex % 2 == 1) mdStyle.tableStripeBackground else Color.Transparent),
            ) {
                widths.forEachIndexed { col, width ->
                    val cell = row.getOrNull(col)
                    Box(Modifier.weight(width.value).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        if (cell != null) {
                            MarkdownProse(
                                cell.runs, mdStyle,
                                mdStyle.tableBody.copy(textAlign = cell.alignment.toTextAlign()),
                                Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TableReader(block: MarkdownBlock.Table, style: ThetaMarkdownStyle, close: () -> Unit) {
    val strings = uiStrings()
    MarkdownFocusReader(strings.get(R.string.focus_table), strings.get(R.string.focus_copy_table),
        { block.visibleTableText() }, close) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Repeat column names per record so large text needs no horizontal panning.
            items(maxOf(1, block.rows.size)) { index ->
                val row = block.rows.getOrNull(index).orEmpty()
                if (index > 0) ThetaDivider(Modifier.padding(vertical = 8.dp))
                if (block.rows.isNotEmpty()) Text(strings.get(R.string.focus_table_row, index + 1, block.rows.size),
                    Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                repeat(maxOf(block.headers.size, row.size)) { col ->
                    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                        block.headers.getOrNull(col)?.let {
                            MarkdownProse(it.runs, style, style.tableHeader)
                        }
                        row.getOrNull(col)?.let {
                            MarkdownProse(it.runs, style, style.tableBody)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownCard(background: Color, borderColor: Color, content: @Composable () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(Modifier.fillMaxWidth().squircleSurface(color = background, cornerRadius = thetaCorner(Corner.TILE))) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { content() }
            }
        }
    } else Surface(
        Modifier.fillMaxWidth(),
        color = background,
        shape = thetaShape(Corner.TILE),
        border = BorderStroke(1.dp, borderColor),
        content = content,
    )
}

private fun TableColumnAlignment.toTextAlign(): TextAlign = when (this) {
    TableColumnAlignment.LEFT -> TextAlign.Start
    TableColumnAlignment.CENTER -> TextAlign.Center
    TableColumnAlignment.RIGHT -> TextAlign.End
}
