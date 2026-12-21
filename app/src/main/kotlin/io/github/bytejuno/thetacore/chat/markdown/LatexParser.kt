package io.github.bytejuno.thetacore.chat.markdown

internal sealed interface LatexNode {
    data class Row(val children: List<LatexNode>) : LatexNode
    data class Symbol(val value: String, val textMode: Boolean = false, val font: String? = null) : LatexNode
    data class Fraction(val numerator: LatexNode, val denominator: LatexNode) : LatexNode
    data class Root(val body: LatexNode, val index: LatexNode? = null) : LatexNode
    data class Script(val base: LatexNode, val subscript: LatexNode?, val superscript: LatexNode?) : LatexNode
    data class Accent(val kind: String, val body: LatexNode) : LatexNode
    data class Environment(val name: String, val rows: List<List<LatexNode>>) : LatexNode
}

/** Small clean-room parser for the math subset rendered by the host. Unknown commands stay visible. */
internal object LatexParser {
    private const val MAX_LATEX_CHARS = 8192
    private const val MAX_DEPTH = 24

    private val symbols = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε",
        "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ",
        "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ",
        "phi" to "φ", "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ",
        "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        "pm" to "±", "mp" to "∓", "times" to "×", "cdot" to "·", "div" to "÷",
        "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "neq" to "≠", "ne" to "≠",
        "approx" to "≈", "equiv" to "≡", "sim" to "∼", "propto" to "∝",
        "infty" to "∞", "to" to "→", "rightarrow" to "→", "leftarrow" to "←",
        "Rightarrow" to "⇒", "Leftarrow" to "⇐", "leftrightarrow" to "↔", "Leftrightarrow" to "⇔",
        "in" to "∈", "notin" to "∉", "subset" to "⊂", "subseteq" to "⊆",
        "supset" to "⊃", "supseteq" to "⊇", "cup" to "∪", "cap" to "∩", "emptyset" to "∅",
        "forall" to "∀", "exists" to "∃", "nabla" to "∇", "partial" to "∂",
        "sum" to "∑", "prod" to "∏", "int" to "∫", "lim" to "lim",
        "sin" to "sin", "cos" to "cos", "tan" to "tan", "log" to "log", "ln" to "ln",
        "exp" to "exp", "max" to "max", "min" to "min",
        "ldots" to "…", "cdots" to "⋯", "dots" to "…",
        "quad" to "  ", "qquad" to "    ", "degree" to "°",
    )

    private val blackboardBold = mapOf(
        "R" to "ℝ", "N" to "ℕ", "Z" to "ℤ", "Q" to "ℚ", "C" to "ℂ", "P" to "ℙ", "E" to "𝔼",
    )

    private val operators = setOf("sum", "prod", "int", "lim", "sin", "cos", "tan", "log", "ln", "exp", "max", "min")
    private val supportedEnvironments = setOf("matrix", "pmatrix", "bmatrix", "vmatrix", "cases", "aligned")

    fun parse(source: String): LatexNode {
        if (source.length > MAX_LATEX_CHARS) return LatexNode.Symbol(source)
        return Parser(source).parse()
    }

    private class Parser(private val source: String) {
        private var index = 0

        fun parse(): LatexNode = row(until = null, depth = 0)

        private fun row(until: Char?, depth: Int): LatexNode {
            if (depth > MAX_DEPTH) {
                val start = index
                while (index < source.length && source[index] != until) index++
                return LatexNode.Symbol(source.substring(start, index))
            }
            val nodes = mutableListOf<LatexNode>()
            while (index < source.length && source[index] != until) {
                when (source[index]) {
                    ' ', '\t', '\r', '\n' -> {
                        index++
                        if (nodes.lastOrNull() != LatexNode.Symbol(" ")) nodes += LatexNode.Symbol(" ")
                    }
                    '^', '_' -> {
                        val op = source[index++]
                        val script = atom(depth + 1)
                        val previous = nodes.lastOrNull()
                        if (previous == null) {
                            nodes += LatexNode.Symbol(if (op == '^') "^" else "_")
                            nodes += script
                        } else {
                            nodes.removeAt(nodes.lastIndex)
                            val old = previous as? LatexNode.Script
                            nodes += LatexNode.Script(
                                base = old?.base ?: previous,
                                subscript = old?.subscript ?: if (op == '_') script else null,
                                superscript = old?.superscript ?: if (op == '^') script else null,
                            )
                        }
                    }
                    else -> nodes += atom(depth + 1)
                }
            }
            return when (nodes.size) {
                0 -> LatexNode.Symbol("")
                1 -> nodes.single()
                else -> LatexNode.Row(nodes)
            }
        }

        private fun skipSpaces() {
            while (index < source.length && source[index].isWhitespace()) index++
        }

        private fun atom(depth: Int): LatexNode {
            if (index >= source.length) return LatexNode.Symbol("")
            if (depth > MAX_DEPTH) return LatexNode.Symbol(source[index++].toString())
            return when (val ch = source[index++]) {
                '{' -> row('}', depth).also { if (index < source.length && source[index] == '}') index++ }
                '\\' -> command(depth)
                else -> LatexNode.Symbol(ch.toString())
            }
        }

        private fun command(depth: Int): LatexNode {
            if (index >= source.length) return LatexNode.Symbol("\\")
            if (!source[index].isLetter()) {
                val escaped = source[index++]
                return when (escaped) {
                    ',' -> LatexNode.Symbol("\u2009")
                    ';', ':' -> LatexNode.Symbol(" ")
                    '!' -> LatexNode.Symbol("")
                    else -> LatexNode.Symbol(escaped.toString())
                }
            }
            val start = index
            while (index < source.length && source[index].isLetter()) index++
            val name = source.substring(start, index)
            fun required(): LatexNode {
                skipSpaces()
                return atom(depth + 1)
            }
            return when (name) {
                "frac", "dfrac", "tfrac" -> LatexNode.Fraction(required(), required())
                "sqrt" -> {
                    skipSpaces()
                    val rootIndex = if (index < source.length && source[index] == '[') {
                        index++
                        row(']', depth + 1).also { if (index < source.length && source[index] == ']') index++ }
                    } else null
                    LatexNode.Root(required(), rootIndex)
                }
                "text", "mathrm", "mathbf", "mathbb", "mathcal" -> {
                    val body = required()
                    val font = when (name) {
                        "mathrm" -> "roman"
                        "mathbf" -> "bold"
                        "mathbb" -> "double"
                        "mathcal" -> "calligraphic"
                        else -> "text"
                    }
                    if (name == "mathbb") applyBlackboard(body, font)
                    else style(body, text = name == "text", font = font)
                }
                "hat", "bar", "vec", "tilde", "dot" -> LatexNode.Accent(name, required())
                "left", "right" -> {
                    skipSpaces()
                    if (index >= source.length) LatexNode.Symbol("")
                    else if (source[index] == '.') { index++; LatexNode.Symbol("") }
                    else atom(depth + 1)
                }
                "begin" -> {
                    val env = groupText() ?: return LatexNode.Symbol("\\begin")
                    environment(env, depth)
                }
                "end" -> LatexNode.Symbol("\\end")
                else -> LatexNode.Symbol(
                    symbols[name] ?: "\\$name",
                    font = if (name in operators) "roman" else null,
                )
            }
        }

        private fun applyBlackboard(node: LatexNode, font: String): LatexNode = when (node) {
            is LatexNode.Row -> LatexNode.Row(node.children.map { applyBlackboard(it, font) })
            is LatexNode.Symbol -> node.copy(value = blackboardBold[node.value] ?: node.value, font = font)
            else -> node
        }

        private fun style(node: LatexNode, text: Boolean, font: String): LatexNode = when (node) {
            is LatexNode.Row -> LatexNode.Row(node.children.map { style(it, text, font) })
            is LatexNode.Symbol -> node.copy(textMode = text, font = font)
            else -> node
        }

        private fun groupText(): String? {
            skipSpaces()
            if (index >= source.length || source[index++] != '{') return null
            val start = index
            var depth = 1
            while (index < source.length && depth > 0) {
                when (source[index]) {
                    '{' -> depth++
                    '}' -> depth--
                }
                index++
            }
            return if (depth == 0) source.substring(start, (index - 1).coerceAtLeast(start)) else null
        }

        private fun environment(name: String, depth: Int): LatexNode {
            if (name !in supportedEnvironments || depth > MAX_DEPTH) return LatexNode.Symbol("\\begin{$name}")
            val bodyStart = index
            val endTag = "\\end{$name}"
            val end = source.indexOf(endTag, bodyStart)
            if (end < 0) return LatexNode.Symbol("\\begin{$name}")
            val body = source.substring(bodyStart, end)
            index = end + endTag.length
            val rows = body.split("\\\\").map { rowText ->
                splitCells(rowText).map { cell -> Parser(cell.trim()).row(until = null, depth = depth + 1) }
            }
            return LatexNode.Environment(name, rows)
        }

        private fun splitCells(row: String): List<String> {
            val result = mutableListOf<String>()
            var depth = 0
            var start = 0
            var i = 0
            while (i < row.length) {
                when (row[i]) {
                    '{' -> depth++
                    '}' -> depth = (depth - 1).coerceAtLeast(0)
                    '&' -> if (depth == 0) { result += row.substring(start, i); start = i + 1 }
                }
                i++
            }
            result += row.substring(start)
            return result
        }
    }
}
