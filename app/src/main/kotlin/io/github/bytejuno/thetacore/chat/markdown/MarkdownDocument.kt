package io.github.bytejuno.thetacore.chat.markdown

import java.net.URI
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.*
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

internal data class MarkdownStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
    val code: Boolean = false,
    val link: String? = null,
)

internal data class MarkdownRun(
    val text: String,
    val style: MarkdownStyle = MarkdownStyle(),
    val latex: String? = null,
)

internal enum class TableColumnAlignment { LEFT, CENTER, RIGHT }

internal data class MarkdownTableCell(
    val runs: List<MarkdownRun>,
    val alignment: TableColumnAlignment = TableColumnAlignment.LEFT,
)

internal sealed interface MarkdownBlock {
    data class Paragraph(val runs: List<MarkdownRun>, val heading: Int = 0) : MarkdownBlock
    data class Code(val text: String, val language: String) : MarkdownBlock
    data class Math(val source: String) : MarkdownBlock
    data class Quote(val blocks: List<MarkdownBlock>) : MarkdownBlock
    data class ListEntry(val marker: String, val blocks: List<MarkdownBlock>, val checked: Boolean? = null) : MarkdownBlock
    data class Table(val headers: List<MarkdownTableCell>, val rows: List<List<MarkdownTableCell>>) : MarkdownBlock
    data object Rule : MarkdownBlock
}

internal data class MarkdownDocument(
    val source: String,
    val blocks: List<MarkdownBlock>,
    val plainFallback: Boolean = false,
)

// Bound parser work on untrusted model text. Larger messages remain selectable in full.
internal const val MAX_MARKDOWN_CHARS = 256 * 1024
internal const val MARKDOWN_TEXT_CHUNK = 4096
private const val MAX_NESTING = 24

/** Validate again at launch time; no intent:, file:, javascript:, credentials or relative URLs. */
internal fun safeMarkdownUrl(destination: String): String? {
    if (destination.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
    val uri = try { URI(destination) } catch (_: Exception) { return null }
    return destination.takeIf {
        (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
            !uri.host.isNullOrEmpty() && uri.rawUserInfo == null
    }
}

/** Avoid splitting a surrogate pair, and prefer original line boundaries for code blocks. */
internal fun markdownTextChunks(text: String, code: Boolean = false): List<String> {
    if (text.isEmpty()) return listOf("")
    val chunks = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        var end = minOf(start + MARKDOWN_TEXT_CHUNK, text.length)
        if (end < text.length) {
            // Search only this chunk; rescanning earlier newline-free text is quadratic.
            var newline = end - 1
            while (newline >= start && text[newline] != '\n') newline--
            if (newline >= start) end = newline + 1
            // A boundary newline terminates this code row, not a new empty Text row.
            else if (code && text[end] == '\n') end++
            else if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        }
        chunks += text.substring(start, end)
        start = end
    }
    return chunks
}

internal fun plainMarkdownDocument(source: String) = MarkdownDocument(
    source, markdownTextChunks(source).map { MarkdownBlock.Paragraph(listOf(MarkdownRun(it))) }, true,
)

internal fun codeChunkDisplay(chunk: String): String = chunk.removeSuffix("\n")

internal fun markdownCodeChunks(text: String): List<String> =
    markdownTextChunks(text, code = true).map(::codeChunkDisplay)

/** AST only: no HTML renderer, image loader, transport or persistence side effects. */
internal object MarkdownParser {
    private fun newParser(spans: IncludeSourceSpans) = Parser.builder()
        .includeSourceSpans(spans)
        .extensions(listOf(StrikethroughExtension.create(), TablesExtension.create()))
        .enabledBlockTypes(setOf(Heading::class.java, ThematicBreak::class.java, FencedCodeBlock::class.java,
            IndentedCodeBlock::class.java, BlockQuote::class.java, ListBlock::class.java))
        .maxOpenBlockParsers(MAX_NESTING)
        .maxInlineNesting(MAX_NESTING)
        .build()

    private val parser = newParser(IncludeSourceSpans.NONE)
    private val checklistParser = newParser(IncludeSourceSpans.BLOCKS)

    private const val MATH_OPEN = '\uE000'
    private const val MATH_CLOSE = '\uE001'
    private val mathToken = Regex("$MATH_OPEN([DI])(\\d+)$MATH_CLOSE")
    private val currencyRange = Regex("""\d+(?:[.,]\d+)?\s+(?:to|-)\s+\d+(?:[.,]\d+)?""", RegexOption.IGNORE_CASE)
    private val currencyNumber = Regex("""\d+(?:[.,]\d+)*""")

    private data class MathEntry(val body: String, val raw: String, val display: Boolean)
    private data class ExtractedLatex(val text: String, val entries: List<MathEntry>)

    fun parse(source: String): MarkdownDocument {
        if (source.length > MAX_MARKDOWN_CHARS) return plainMarkdownDocument(source)
        return try {
            val extracted = extractLatex(source)
            val hasMarker = "[ ]" in source || source.contains("[x]", ignoreCase = true)
            val root = (if (hasMarker) checklistParser else parser).parse(extracted.text)
            // A short input can still contain thousands of tiny layout nodes. Keep the full
            // original text instead of building an unbounded Compose tree in one chat item.
            var count = 0
            root.accept(object : AbstractVisitor() {
                override fun visitChildren(parent: Node) {
                    count++
                    if (count <= 2000) super.visitChildren(parent)
                }
            })
            if (count > 2000) plainMarkdownDocument(source)
            else MarkdownDocument(source, blocks(root, extracted))
        }
        catch (_: IllegalArgumentException) { plainMarkdownDocument(source) }
    }

    private fun blocks(parent: Node, extracted: ExtractedLatex): List<MarkdownBlock> = buildList {
        val math = extracted.entries
        var node = parent.firstChild
        while (node != null) {
            when (node) {
                is Paragraph -> {
                    val display = singleDisplayMath(node, math)
                    if (display != null) add(MarkdownBlock.Math(display))
                    else add(MarkdownBlock.Paragraph(inlines(node, math = math)))
                }
                is Heading -> add(MarkdownBlock.Paragraph(inlines(node, math = math), node.level))
                is FencedCodeBlock -> add(MarkdownBlock.Code(node.literal, node.info.substringBefore(' ').take(80)))
                is IndentedCodeBlock -> add(MarkdownBlock.Code(node.literal, ""))
                is BlockQuote -> add(MarkdownBlock.Quote(blocks(node, extracted)))
                is ListBlock -> {
                    var item = node.firstChild
                    var number = (node as? OrderedList)?.markerStartNumber ?: 1
                    while (item != null) {
                        val children = blocks(item, extracted)
                        if (node is OrderedList) add(MarkdownBlock.ListEntry("${number++}.", children))
                        else add(bullet(item, children, extracted.text))
                        item = item.next
                    }
                }
                is TableBlock -> parseTable(node, math)?.let(::add)
                is ThematicBreak -> add(MarkdownBlock.Rule)
                else -> addAll(blocks(node, extracted))
            }
            node = node.next
        }
    }

    // Check both the literal source and the parsed text: escapes, entities, links and
    // inline code can look like a checkbox after Markdown has decoded them.
    private fun bullet(item: Node, children: List<MarkdownBlock>, source: String): MarkdownBlock.ListEntry {
        val ordinary = MarkdownBlock.ListEntry("•", children)
        val node = item.firstChild as? Paragraph ?: return ordinary
        val start = node.sourceSpans.firstOrNull()?.inputIndex ?: return ordinary
        val paragraph = children.firstOrNull() as? MarkdownBlock.Paragraph ?: return ordinary
        val first = paragraph.runs.firstOrNull() ?: return ordinary
        val text = first.text
        if (text.length < 4 || text[3] !in " \t" || !source.startsWith(text.take(4), start)) return ordinary
        val checked = when (text.take(3)) {
            "[ ]" -> false
            "[x]", "[X]" -> true
            else -> return ordinary
        }
        val rest = text.drop(4).trimStart()
        val runs = if (rest.isEmpty()) paragraph.runs.drop(1)
            else listOf(first.copy(text = rest)) + paragraph.runs.drop(1)
        if (runs.none { it.text.isNotBlank() }) return ordinary
        return MarkdownBlock.ListEntry(if (checked) "☑" else "☐", listOf(paragraph.copy(runs = runs)) + children.drop(1), checked)
    }

    private fun singleDisplayMath(paragraph: Paragraph, math: List<MathEntry>): String? {
        if (math.isEmpty()) return null
        val first = paragraph.firstChild as? Text ?: return null
        if (first.next != null) return null
        val match = mathToken.matchEntire(first.literal.trim()) ?: return null
        if (match.groupValues[1] != "D") return null
        val index = match.groupValues[2].toIntOrNull() ?: return null
        return math.getOrNull(index)?.body
    }

    private fun parseTable(table: TableBlock, math: List<MathEntry>): MarkdownBlock.Table? {
        val headers = mutableListOf<MarkdownTableCell>()
        val rows = mutableListOf<List<MarkdownTableCell>>()
        var section = table.firstChild
        while (section != null) {
            when (section) {
                is TableHead -> {
                    var row = section.firstChild
                    while (row != null) {
                        if (row is TableRow && headers.isEmpty()) headers += parseTableRow(row, math)
                        row = row.next
                    }
                }
                is TableBody -> {
                    var row = section.firstChild
                    while (row != null) {
                        if (row is TableRow) rows += parseTableRow(row, math)
                        row = row.next
                    }
                }
            }
            section = section.next
        }
        return if (headers.isEmpty() && rows.isEmpty()) null else MarkdownBlock.Table(headers, rows)
    }

    private fun parseTableRow(row: TableRow, math: List<MathEntry>): List<MarkdownTableCell> = buildList {
        var cell = row.firstChild
        while (cell != null) {
            if (cell is TableCell) {
                val alignment = when (cell.alignment) {
                    TableCell.Alignment.CENTER -> TableColumnAlignment.CENTER
                    TableCell.Alignment.RIGHT -> TableColumnAlignment.RIGHT
                    else -> TableColumnAlignment.LEFT
                }
                add(MarkdownTableCell(inlines(cell, math = math), alignment))
            }
            cell = cell.next
        }
    }

    private fun inlines(
        parent: Node,
        style: MarkdownStyle = MarkdownStyle(),
        math: List<MathEntry> = emptyList(),
    ): List<MarkdownRun> = buildList {
        var node = parent.firstChild
        while (node != null) {
            when (node) {
                is Text -> addAll(expandMathRuns(node.literal, style, math))
                is Code -> add(MarkdownRun(node.literal, style.copy(code = true)))
                is HtmlInline -> add(MarkdownRun(restoreMathRaw(node.literal, math), style)) // tags stay literal, never interpreted
                is SoftLineBreak, is HardLineBreak -> add(MarkdownRun("\n", style))
                is StrongEmphasis -> addAll(inlines(node, style.copy(bold = true), math))
                is Emphasis -> addAll(inlines(node, style.copy(italic = true), math))
                is Strikethrough -> addAll(inlines(node, style.copy(strike = true), math))
                is Link -> addAll(inlines(node, style.copy(link = safeMarkdownUrl(node.destination)), math))
                is Image -> addAll(inlines(node, style.copy(link = null), math)) // alt text only, including remote images
                else -> addAll(inlines(node, style, math))
            }
            node = node.next
        }
    }

    private fun expandMathRuns(text: String, style: MarkdownStyle, math: List<MathEntry>): List<MarkdownRun> {
        if (math.isEmpty() || MATH_OPEN !in text) return listOf(MarkdownRun(text, style))
        val runs = mutableListOf<MarkdownRun>()
        var cursor = 0
        for (match in mathToken.findAll(text)) {
            if (match.range.first > cursor) {
                runs += MarkdownRun(text.substring(cursor, match.range.first), style)
            }
            val index = match.groupValues[2].toIntOrNull()
            val entry = index?.let { math.getOrNull(it) }
            if (entry != null) runs += MarkdownRun(entry.raw, style, latex = entry.body)
            else runs += MarkdownRun(match.value, style)
            cursor = match.range.last + 1
        }
        if (cursor < text.length) runs += MarkdownRun(text.substring(cursor), style)
        return runs
    }

    private fun restoreMathRaw(text: String, math: List<MathEntry>): String {
        if (math.isEmpty() || MATH_OPEN !in text) return text
        return mathToken.replace(text) { match ->
            val index = match.groupValues[2].toIntOrNull()
            index?.let { math.getOrNull(it)?.raw } ?: match.value
        }
    }

    private fun extractLatex(source: String): ExtractedLatex {
        if (MATH_OPEN in source || MATH_CLOSE in source) return ExtractedLatex(source, emptyList())
        if ('$' !in source && "\\(" !in source && "\\[" !in source) return ExtractedLatex(source, emptyList())
        val entries = mutableListOf<MathEntry>()
        val out = StringBuilder(source.length)
        var i = 0
        var atLineStart = true
        var fenceChar = '\u0000'
        var fenceLen = 0
        while (i < source.length) {
            if (atLineStart) {
                val fence = matchFence(source, i)
                if (fence != null) {
                    val (ch, len, lineEnd) = fence
                    if (fenceChar == '\u0000') {
                        fenceChar = ch; fenceLen = len
                    } else if (ch == fenceChar && len >= fenceLen && isRestOfLineBlank(source, i, lineEnd, ch)) {
                        fenceChar = '\u0000'; fenceLen = 0
                    }
                    out.append(source, i, lineEnd)
                    i = lineEnd
                    atLineStart = i == 0 || source[i - 1] == '\n'
                    continue
                }
            }
            if (fenceChar != '\u0000') {
                val nl = source.indexOf('\n', i)
                val end = if (nl < 0) source.length else nl + 1
                out.append(source, i, end)
                i = end
                atLineStart = true
                continue
            }
            val ch = source[i]
            if (ch == '`') {
                val runEnd = countRun(source, i, '`')
                val tickLen = runEnd - i
                val close = findClosingBackticks(source, runEnd, tickLen)
                if (close >= 0) {
                    val spanEnd = close + tickLen
                    out.append(source, i, spanEnd)
                    atLineStart = spanEnd > 0 && source[spanEnd - 1] == '\n'
                    i = spanEnd
                } else {
                    out.append(source, i, runEnd)
                    atLineStart = false
                    i = runEnd
                }
                continue
            }
            if (ch == '\\' && i + 1 < source.length) {
                val next = source[i + 1]
                if (next == '\\' || next == '$') {
                    out.append(ch).append(next)
                    i += 2
                    atLineStart = false
                    continue
                }
                if (next == '[') {
                    val close = findUnescapedClose(source, i + 2, "\\]", allowNewline = true)
                    if (close >= 0) {
                        val body = source.substring(i + 2, close).trim()
                        if (body.isNotEmpty()) {
                            val end = close + 2
                            val raw = source.substring(i, end)
                            val token = "$MATH_OPEN" + "D${entries.size}$MATH_CLOSE"
                            entries += MathEntry(body, raw, display = true)
                            out.append(token)
                            i = end
                            atLineStart = false
                            continue
                        }
                    }
                }
                if (next == '(') {
                    val close = findUnescapedClose(source, i + 2, "\\)", allowNewline = false)
                    if (close >= 0) {
                        val body = source.substring(i + 2, close).trim()
                        if (body.isNotEmpty()) {
                            val end = close + 2
                            val raw = source.substring(i, end)
                            val token = "$MATH_OPEN" + "I${entries.size}$MATH_CLOSE"
                            entries += MathEntry(body, raw, display = false)
                            out.append(token)
                            i = end
                            atLineStart = false
                            continue
                        }
                    }
                }
            }
            if (ch == '$') {
                if (i + 1 < source.length && source[i + 1] == '$') {
                    val close = findUnescapedClose(source, i + 2, "$$", allowNewline = true)
                    if (close >= 0) {
                        val body = source.substring(i + 2, close).trim()
                        if (body.isNotEmpty()) {
                            val end = close + 2
                            val raw = source.substring(i, end)
                            val token = "$MATH_OPEN" + "D${entries.size}$MATH_CLOSE"
                            entries += MathEntry(body, raw, display = true)
                            out.append(token)
                            i = end
                            atLineStart = false
                            continue
                        }
                    }
                    out.append("$$")
                    i += 2
                    atLineStart = false
                    continue
                }
                val parsed = matchInlineDollar(source, i)
                if (parsed != null) {
                    val (end, body) = parsed
                    val raw = source.substring(i, end)
                    val token = "$MATH_OPEN" + "I${entries.size}$MATH_CLOSE"
                    entries += MathEntry(body, raw, display = false)
                    out.append(token)
                    i = end
                    atLineStart = false
                    continue
                }
            }
            out.append(ch)
            atLineStart = ch == '\n'
            i++
        }
        return if (entries.isEmpty()) ExtractedLatex(source, emptyList())
        else ExtractedLatex(out.toString(), entries)
    }

    private fun matchFence(source: String, lineStart: Int): Triple<Char, Int, Int>? {
        var j = lineStart
        var spaces = 0
        while (j < source.length && source[j] == ' ' && spaces < 3) { j++; spaces++ }
        if (j >= source.length) return null
        val ch = source[j]
        if (ch != '`' && ch != '~') return null
        val runEnd = countRun(source, j, ch)
        val len = runEnd - j
        if (len < 3) return null
        val nl = source.indexOf('\n', runEnd)
        val lineEnd = if (nl < 0) source.length else nl + 1
        return Triple(ch, len, lineEnd)
    }

    private fun isRestOfLineBlank(source: String, lineStart: Int, lineEnd: Int, fenceChar: Char): Boolean {
        var j = lineStart
        while (j < lineEnd && source[j] == ' ') j++
        while (j < lineEnd && source[j] == fenceChar) j++
        while (j < lineEnd) {
            val c = source[j]
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n') return false
            j++
        }
        return true
    }

    private fun countRun(source: String, start: Int, ch: Char): Int {
        var j = start
        while (j < source.length && source[j] == ch) j++
        return j
    }

    private fun findClosingBackticks(source: String, start: Int, length: Int): Int {
        var j = start
        while (j < source.length) {
            if (source[j] == '`') {
                val end = countRun(source, j, '`')
                if (end - j == length) return j
                j = end
            } else j++
        }
        return -1
    }

    private fun findUnescapedClose(source: String, start: Int, close: String, allowNewline: Boolean): Int {
        var j = start
        while (j <= source.length - close.length) {
            val c = source[j]
            if (!allowNewline && c == '\n') return -1
            if (c == '\\') {
                if (source.startsWith(close, j) && !isEscaped(source, j)) return j
                j += 2
                continue
            }
            if (source.startsWith(close, j)) return j
            j++
        }
        return -1
    }

    private fun isEscaped(source: String, index: Int): Boolean {
        var backslashes = 0
        var j = index - 1
        while (j >= 0 && source[j] == '\\') { backslashes++; j-- }
        return backslashes % 2 == 1
    }

    private fun matchInlineDollar(source: String, start: Int): Pair<Int, String>? {
        val bodyStart = start + 1
        if (bodyStart >= source.length) return null
        val prev = if (start > 0) source[start - 1] else ' '
        if (prev.isLetterOrDigit() || prev == '$') return null
        val first = source[bodyStart]
        if (first.isWhitespace() || first == '$') return null
        var j = bodyStart
        while (j < source.length) {
            val c = source[j]
            if (c == '\n') return null
            if (c == '\\') { j += 2; continue }
            if (c == '$') {
                if (j == bodyStart || source[j - 1].isWhitespace()) return null
                val next = j + 1
                if (next < source.length && source[next].isDigit()) return null
                val body = source.substring(bodyStart, j)
                if (currencyRange.matches(body)) return null
                if (currencyNumber.matches(body) &&
                    (next == source.length || source[next].isWhitespace() || source[next].isLetter() || source[next] in ",.;:!?)]}")
                ) return null
                return next to body
            }
            j++
        }
        return null
    }
}
