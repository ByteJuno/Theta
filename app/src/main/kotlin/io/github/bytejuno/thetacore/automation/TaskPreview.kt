package io.github.bytejuno.thetacore.automation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import io.github.bytejuno.thetacore.chat.markdown.MarkdownBlock
import io.github.bytejuno.thetacore.chat.markdown.MarkdownParser
import io.github.bytejuno.thetacore.chat.markdown.MarkdownRun

/** The saved summary stays searchable and selectable. A preview never opens links or loads attachments. */
@Composable
internal fun taskPreview(source: String): AnnotatedString = remember(source) { formatTaskPreview(source) }

private val MARKDOWN_MARKERS = setOf('*', '_', '`', '~', '#', '[', '>', '|', '-')

internal fun formatTaskPreview(source: String): AnnotatedString {
    if (source.length > 2000 || source.none { it in MARKDOWN_MARKERS }) return AnnotatedString(source)
    val doc = MarkdownParser.parse(source)
    if (doc.plainFallback) return AnnotatedString(source)
    val text = buildAnnotatedString {
        fun runs(items: List<MarkdownRun>, heading: Boolean = false) {
            items.forEach { run ->
                val style = run.style
                withStyle(SpanStyle(
                    fontWeight = if (heading || style.bold) FontWeight.SemiBold else null,
                    fontStyle = if (style.italic) FontStyle.Italic else null,
                    fontFamily = if (style.code) FontFamily.Monospace else null,
                    textDecoration = if (style.strike) TextDecoration.LineThrough else null,
                )) { append(run.text) }
            }
        }
        fun blocks(items: List<MarkdownBlock>) {
            items.forEachIndexed { index, block ->
                if (index > 0) append('\n')
                when (block) {
                    is MarkdownBlock.Paragraph -> runs(block.runs, block.heading > 0)
                    is MarkdownBlock.Code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(block.text.trimEnd()) }
                    is MarkdownBlock.Math -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(block.source) }
                    is MarkdownBlock.ListEntry -> { append(block.marker); append(' '); blocks(block.blocks) }
                    is MarkdownBlock.Quote -> blocks(block.blocks)
                    is MarkdownBlock.Table -> (listOf(block.headers) + block.rows).forEachIndexed { i, row ->
                        if (i > 0) append('\n')
                        row.forEachIndexed { column, cell ->
                            if (column > 0) append(' ')
                            runs(cell.runs, i == 0)
                        }
                    }
                    MarkdownBlock.Rule -> Unit
                }
            }
        }
        blocks(doc.blocks)
    }
    return if (text.isBlank()) AnnotatedString(source) else text
}
