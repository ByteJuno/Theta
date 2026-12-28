package io.github.bytejuno.thetacore.chat.markdown

import org.junit.Assert.*
import org.junit.Test

class MarkdownDocumentTest {
    @Test fun checklistMarkersKeepSourceStylesAndNestedStructure() {
        val text = "Before \$x\$\r\n\r\n- [X] **Build**\r\n  - [ ] [Test](https://example.com)\r\n- [x] Ship"
        val doc = MarkdownParser.parse(text)
        assertEquals(text, doc.source)
        val entry = doc.blocks[1] as MarkdownBlock.ListEntry
        assertEquals(true, entry.checked)
        assertEquals("☑", entry.marker)
        val title = (entry.blocks.first() as MarkdownBlock.Paragraph).runs.single()
        assertEquals("Build", title.text)
        assertTrue(title.style.bold)
        val child = entry.blocks.last() as MarkdownBlock.ListEntry
        assertEquals(false, child.checked)
        assertEquals("☐", child.marker)
        val link = (child.blocks.single() as MarkdownBlock.Paragraph).runs.single()
        assertEquals("Test", link.text)
        assertEquals("https://example.com", link.style.link)
        assertEquals(true, (doc.blocks.last() as MarkdownBlock.ListEntry).checked)
    }

    @Test fun checkboxLookalikesRemainOrdinaryLists() {
        for (line in listOf("- [x]", "- [ ]missing space", "- [x](https://example.com) title",
            "- `[x] code`", "- \\[x] escaped", "- &#91;x] entity", "1. [x] numbered", "- **[x] bold**")) {
            val item = MarkdownParser.parse("[ ]\n\n$line").blocks.last() as MarkdownBlock.ListEntry
            assertNull(line, item.checked)
        }
    }

    @Test fun rendersCommonInlineStylesAndPreservesRawSource() {
        val source = "A **bold** *italic* ~~old~~ `a < b` &amp; 中文 😀"
        val result = MarkdownParser.parse(source)
        assertEquals(source, result.source)
        val runs = (result.blocks.single() as MarkdownBlock.Paragraph).runs
        assertTrue(runs.any { it.text == "bold" && it.style.bold })
        assertTrue(runs.any { it.text == "italic" && it.style.italic })
        assertTrue(runs.any { it.text == "old" && it.style.strike })
        assertTrue(runs.any { it.text == "a < b" && it.style.code })
        assertTrue(runs.joinToString("") { it.text }.contains("& 中文 😀"))
    }

    @Test fun openFenceAndEmphasisAreSafeAtEveryStreamingPrefix() {
        val source = "**start**\n\n```kotlin\nval x = \"**not bold**\"\nprintln(x)"
        for (end in 0..source.length) assertEquals(source.take(end), MarkdownParser.parse(source.take(end)).source)
        val blocks = MarkdownParser.parse(source).blocks
        val code = blocks.last() as MarkdownBlock.Code
        assertEquals("kotlin", code.language)
        assertEquals("val x = \"**not bold**\"\nprintln(x)\n", code.text)
        assertFalse(MarkdownParser.parse("**unfinished").plainFallback)
    }

    @Test fun orderedAndNestedListsKeepNumberingAndStructure() {
        val blocks = MarkdownParser.parse("3. first\n   - nested\n     1. deep\n4. second").blocks
        assertEquals(listOf("3.", "4."), blocks.map { (it as MarkdownBlock.ListEntry).marker })
        val nested = (blocks.first() as MarkdownBlock.ListEntry).blocks[1] as MarkdownBlock.ListEntry
        assertEquals("•", nested.marker)
        assertEquals("1.", (nested.blocks[1] as MarkdownBlock.ListEntry).marker)
    }

    @Test fun headingsQuotesRulesAndIndentedCodeHaveDistinctBlocks() {
        val blocks = MarkdownParser.parse("## Title\n\n> quoted\n\n---\n\n    code\n").blocks
        assertEquals(2, (blocks[0] as MarkdownBlock.Paragraph).heading)
        assertTrue(blocks[1] is MarkdownBlock.Quote)
        assertEquals(MarkdownBlock.Rule, blocks[2])
        assertEquals("code\n", (blocks[3] as MarkdownBlock.Code).text)
    }

    @Test fun unsafeSchemesAndAmbiguousDestinationsNeverBecomeLinks() {
        listOf("javascript:alert(1)", "file:///etc/passwd", "data:text/html,hi", "intent://example",
            "mailto:a@b.com", "//example.com", "https://", "https://a\\b.com", "https://a.com\n",
            "https://user:pass@example.com", "http:example.com", "https://a.com/a b").forEach {
            assertNull(it, safeMarkdownUrl(it))
        }
        listOf("https://example.com/a?q=1#ok", "HTTP://example.com", "https://127.0.0.1:8080/a").forEach {
            assertEquals(it, safeMarkdownUrl(it))
        }
        val runs = (MarkdownParser.parse("[danger](javascript:alert%281%29) [ok](https://example.com)")
            .blocks.single() as MarkdownBlock.Paragraph).runs
        assertNull(runs.first { it.text == "danger" }.style.link)
        assertEquals("https://example.com", runs.first { it.text == "ok" }.style.link)
    }

    @Test fun htmlStaysLiteralAndImageOnlyContributesAltText() {
        val source = "<script>alert(1)</script>\n\n![a **picture**](https://example.com/track.png)"
        val blocks = MarkdownParser.parse(source).blocks.map { it as MarkdownBlock.Paragraph }
        assertEquals("<script>alert(1)</script>", blocks[0].runs.joinToString("") { it.text })
        assertEquals("a picture", blocks[1].runs.joinToString("") { it.text })
        assertTrue(blocks.flatMap { it.runs }.all { it.style.link == null })
    }

    @Test fun longCodeIsPreservedExactlyForCopyAndChunkedForLayout() {
        val code = "😀".repeat(20000) + "\nlast line\n"
        val block = MarkdownParser.parse("```text\n$code```").blocks.single() as MarkdownBlock.Code
        assertEquals(code, block.text)
        val chunks = markdownTextChunks(block.text)
        assertEquals(code, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= MARKDOWN_TEXT_CHUNK })
        assertTrue(chunks.none { it.last().isHighSurrogate() || it.first().isLowSurrogate() })
    }

    @Test fun oversizedInputFallsBackWithoutTruncation() {
        val source = "**" + "z".repeat(MAX_MARKDOWN_CHARS) + "**"
        val doc = MarkdownParser.parse(source)
        assertTrue(doc.plainFallback)
        assertEquals(source, doc.blocks.flatMap { (it as MarkdownBlock.Paragraph).runs }.joinToString("") { it.text })
    }

    @Test fun codeLineBoundaryDoesNotCreateBlankRowsAndKeepsRealBlankLines() {
        for (length in listOf(MARKDOWN_TEXT_CHUNK, MARKDOWN_TEXT_CHUNK * 2)) {
            val line = "x".repeat(length)
            val rows = List(length / MARKDOWN_TEXT_CHUNK) { "x".repeat(MARKDOWN_TEXT_CHUNK) }
            assertEquals(rows, markdownCodeChunks("$line\n"))
            assertEquals(rows + "next", markdownCodeChunks("$line\nnext\n"))
            assertEquals(rows + "\nnext", markdownCodeChunks("$line\n\nnext\n"))
            assertEquals(rows + "", markdownCodeChunks("$line\n\n"))
        }
        assertEquals(listOf(""), markdownCodeChunks(""))
        assertEquals(listOf(""), markdownCodeChunks("\n"))
        val code = "😀".repeat(MARKDOWN_TEXT_CHUNK) + "\nlast\n"
        val chunks = markdownTextChunks(code, code = true)
        assertEquals(code, chunks.joinToString(""))
        assertTrue(chunks.none { it.last().isHighSurrogate() || it.first().isLowSurrogate() })
        assertTrue(markdownCodeChunks(code).all { it.length <= MARKDOWN_TEXT_CHUNK })
    }

    @Test fun tinyBlockFloodFallsBackWithoutDroppingText() {
        val source = "a\n\n".repeat(3000)
        val doc = MarkdownParser.parse(source)
        assertTrue(doc.plainFallback)
        assertEquals(source, doc.source)
    }

    @Test fun deepNestingAndMalformedUnicodeDoNotCrash() {
        listOf(
            "> ".repeat(10000) + "end",
            "[".repeat(10000) + "x" + "]".repeat(10000),
            "*".repeat(10000),
            "\u0000\uD800 &unknown; &#xD800; \\* literal",
            "![x](file:///tmp/x) <img src=\"https://example.com/x\">",
        ).forEach { assertEquals(it, MarkdownParser.parse(it).source) }
    }

    @Test fun referenceLinksResolveAndEscapedSyntaxStaysText() {
        val doc = MarkdownParser.parse("[site][id] and \\*literal\\*\n\n[id]: https://example.com")
        val runs = (doc.blocks.single() as MarkdownBlock.Paragraph).runs
        assertEquals("https://example.com", runs.first().style.link)
        assertEquals("site and *literal*", runs.joinToString("") { it.text })
    }

    @Test fun gfmTablesParseHeadersRowsAlignmentsAndInlineFormatting() {
        val source = "| Page | Details | Score |\n|:---|:---:|---:|\n| **Home** | Clean `layout` | 10 |\n| Settings | Grouped cards | 9 |"
        for (end in 0..source.length) assertEquals(source.take(end), MarkdownParser.parse(source.take(end)).source)
        val table = MarkdownParser.parse(source).blocks.single() as MarkdownBlock.Table
        assertEquals(listOf("Page", "Details", "Score"), table.headers.map { c -> c.runs.joinToString("") { it.text } })
        assertEquals(listOf(TableColumnAlignment.LEFT, TableColumnAlignment.CENTER, TableColumnAlignment.RIGHT), table.headers.map { it.alignment })
        assertEquals(2, table.rows.size)
        assertTrue(table.rows[0][0].runs.single().style.bold)
        assertTrue(table.rows[0][1].runs.any { it.text == "layout" && it.style.code })
        assertEquals("9", table.rows[1][2].runs.single().text)
    }

    @Test fun displayMathParsesDollarAndBracketDelimiters() {
        val source = "Before\n\n\$\$E = mc^2\$\$\n\n\\[\n\\frac{1}{2}\n\\]\n\nAfter"
        val doc = MarkdownParser.parse(source)
        assertEquals(source, doc.source)
        assertEquals(MarkdownBlock.Math("E = mc^2"), doc.blocks[1])
        assertEquals(MarkdownBlock.Math("\\frac{1}{2}"), doc.blocks[2])
    }

    @Test fun inlineMathRequiresTightDelimitersProtectsEmphasisAndCurrency() {
        val source = "Compute \$a_i + b_j\$ and \\(x_1 * y_2\\) with \$5 to \$10 or \$19.99 and \\\$x\\\$ literal."
        val doc = MarkdownParser.parse(source)
        assertEquals(source, doc.source)
        val runs = (doc.blocks.single() as MarkdownBlock.Paragraph).runs
        val mathRuns = runs.filter { it.latex != null }
        assertEquals(listOf("a_i + b_j", "x_1 * y_2"), mathRuns.map { it.latex })
        assertTrue(runs.none { it.style.italic })
        assertTrue(runs.first().text.endsWith("Compute "))
        val plainText = runs.filter { it.latex == null }.joinToString("") { it.text }
        assertTrue(plainText.contains("\$5 to \$10"))
        assertTrue(plainText.contains("\$19.99"))
        assertTrue(plainText.contains("\$x\$"))
    }

    @Test fun codeBlocksAndInlineCodeIgnoreMathDelimitersAndStreamingPrefixesStaySafe() {
        val source = "Inline `\$a_i\$` and `\\(x\\)`\n\n```\n\$\$a + b\$\$\n```\n\nResult: \$x^2 + y^2 = z^2\$"
        for (end in 0..source.length) {
            assertEquals(source.take(end), MarkdownParser.parse(source.take(end)).source)
        }
        val doc = MarkdownParser.parse(source)
        val code = doc.blocks[1] as MarkdownBlock.Code
        assertEquals("\$\$a + b\$\$\n", code.text)
        val last = doc.blocks[2] as MarkdownBlock.Paragraph
        assertEquals(listOf("x^2 + y^2 = z^2"), last.runs.mapNotNull { it.latex })
        val first = doc.blocks[0] as MarkdownBlock.Paragraph
        assertTrue(first.runs.none { it.latex != null })
    }

    @Test fun privateUseSentinelsSkipExtractionSafely() {
        val source = "raw \uE000I0\uE001 \$x\$"
        val doc = MarkdownParser.parse(source)
        assertEquals(source, doc.source)
        val runs = (doc.blocks.single() as MarkdownBlock.Paragraph).runs
        assertTrue(runs.none { it.latex != null })
    }
}
