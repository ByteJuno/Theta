package io.github.bytejuno.thetacore.chat.markdown

import org.junit.Assert.*
import org.junit.Test

class LatexParserTest {
    @Test fun parsesFractionsRootsScriptsAndAccents() {
        val frac = LatexParser.parse("\\frac{a+b}{c-d}") as LatexNode.Fraction
        assertTrue(frac.numerator is LatexNode.Row)
        assertTrue(frac.denominator is LatexNode.Row)

        val root = LatexParser.parse("\\sqrt[3]{x}") as LatexNode.Root
        assertEquals(LatexNode.Symbol("3"), root.index)
        assertEquals(LatexNode.Symbol("x"), root.body)

        val script = LatexParser.parse("x_i^2") as LatexNode.Script
        assertEquals(LatexNode.Symbol("x"), script.base)
        assertEquals(LatexNode.Symbol("i"), script.subscript)
        assertEquals(LatexNode.Symbol("2"), script.superscript)

        val accent = LatexParser.parse("\\vec{v}") as LatexNode.Accent
        assertEquals("vec", accent.kind)
        assertEquals(LatexNode.Symbol("v"), accent.body)
    }

    @Test fun mapsGreekOperatorsBlackboardAndLeftRight() {
        val row = LatexParser.parse("\\alpha + \\beta \\le \\infty \\in \\mathbb{R} \\left(x\\right.)") as LatexNode.Row
        val values = row.children.mapNotNull { (it as? LatexNode.Symbol)?.value }
        assertTrue("α" in values)
        assertTrue("β" in values)
        assertTrue("≤" in values)
        assertTrue("∞" in values)
        assertTrue("∈" in values)
        assertTrue("ℝ" in values)
        assertTrue("(" in values)
        assertTrue(")" in values)
    }

    @Test fun parsesMatrixCasesAndKeepsUnknownCommandsVisible() {
        val matrix = LatexParser.parse("\\begin{pmatrix}1 & 2 \\\\ 3 & 4\\end{pmatrix}") as LatexNode.Environment
        assertEquals("pmatrix", matrix.name)
        assertEquals(2, matrix.rows.size)
        assertEquals(2, matrix.rows[0].size)

        val cases = LatexParser.parse("\\begin{cases}x & x > 0 \\\\ 0 & \\text{else}\\end{cases}") as LatexNode.Environment
        assertEquals("cases", cases.name)
        assertEquals(2, cases.rows.size)

        val unknown = LatexParser.parse("\\mycustomop") as LatexNode.Symbol
        assertEquals("\\mycustomop", unknown.value)
    }

    @Test fun deeplyNestedInputDoesNotOverflowStack() {
        val nested = "{".repeat(120) + "x" + "}".repeat(120)
        assertNotNull(LatexParser.parse(nested))
        val long = "x+".repeat(5000)
        assertEquals(LatexNode.Symbol(long), LatexParser.parse(long))
    }
}
