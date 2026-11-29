package io.github.bytejuno.thetacore.agent.run

import java.io.StringWriter
import java.io.Writer
import java.util.BitSet

/** Export-scoped filtering. Original text is inspected before title compaction or markup escaping. */
class ExportRedactor(secrets: Collection<String> = emptyList()) {
    private val secrets = secrets.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
    fun text(input: String): String = StringWriter().also { write(input, it) }.toString()
    fun write(input: String, output: Writer) { stream(output).block(sequenceOf(input)) }
    internal fun stream(output: Writer) = Stream(output)

    internal fun title(parts: Sequence<String>, maxCharacters: Int): String {
        // Continue inspecting the complete input, but retain only a bounded, already-safe prefix.
        val prefix = StringBuilder()
        val output = object : Writer() {
            override fun write(chars: CharArray, offset: Int, length: Int) {
                val count = minOf(length, 1024 - prefix.length)
                if (count > 0) prefix.append(chars, offset, count)
            }
            override fun flush() {}
            override fun close() {}
        }
        stream(output).block(parts)
        return compactSessionPreview(sequenceOf(prefix.toString()), maxCharacters).ifEmpty { "Conversation" }
    }

    /** One stream per document body: credential/PEM context survives part and message boundaries. */
    internal inner class Stream(private val output: Writer) {
        private var privateKey = false
        private var awaitingValue = false
        private var labelClosing = ""
        private var labelCodeLength = 0
        // Track the entire span before a label, independently of the bounded recognition window.
        private var codeLength = 0
        private var codeRun = 0
        private var codeEscaped = false
        private var quoted: Char? = null
        private var singleQuotePending = false
        private var escaped = false
        private var fence: CredentialFence? = null
        private var scalarIndent: Int? = null
        private var valueIndent = 0
        private var indent = 0
        private var atIndent = true
        private var continuation = false
        private var sensitive = false
        private val field = StringBuilder()
        private val pem = StringBuilder()
        private val pending = StringBuilder()
        private val line = StringBuilder()
        private val masked = BitSet()
        private var oversized = false
        private val urlPrefix = StringBuilder()
        private var inUrl = false

        fun block(parts: Sequence<String>) {
            for (part in parts) {
                for (character in part) {
                    pending.append(character)
                    drainSecret(final = false)
                }
                // An opaque over-limit part must not swallow the next readable text block.
                if (oversized) { flushLine(endOfLine = false); output.write("\n") }
            }
            drainSecret(final = true)
            flushLine()
        }

        // Match configured secrets before splitting lines; adjacent text parts are a continuous input.
        // Retained memory is bounded by one line, two small context windows and the longest secret.
        private fun drainSecret(final: Boolean) {
            while (pending.isNotEmpty()) {
                val prefix = secrets.any { it.startsWith(pending) }
                if (prefix && !final) return
                val exact = secrets.firstOrNull { pending.startsWith(it) }
                // Mark the matched input for rendering. Syntax inspection always sees the
                // original characters, including delimiters and newlines inside a secret.
                val count = exact?.length ?: if (prefix) pending.length else 1
                for (i in 0 until count) accept(pending[i], exact != null || prefix)
                pending.delete(0, count)
            }
        }
        private fun accept(character: Char, hide: Boolean) {
            if (character == '\n') { flushLine(); output.write("\n") }
            else {
                // Inspect even characters omitted from the output buffer. Truncation is not a
                // syntax boundary: a credential or PEM header can start after the line cap.
                inspect(character)
                if (inUrl) {
                    if (!character.isWhitespace() && character !in "<>") return
                    inUrl = false
                    urlPrefix.setLength(0)
                }
                if (urlPrefix.length == 8) urlPrefix.deleteCharAt(0)
                urlPrefix.append(character.lowercaseChar())
                val scheme = URL_SCHEMES.firstOrNull { urlPrefix.endsWith(it) }
                if (scheme != null) {
                    // The prefix can straddle a discarded output segment. Keep recognition
                    // independent of that segment and omit every suffix until a real terminator.
                    line.setLength(maxOf(0, line.length - scheme.length + 1))
                    if (masked.length() > line.length) masked.clear(line.length, masked.length())
                    for (safe in "[URL omitted]") appendOutput(safe)
                    inUrl = true
                    urlPrefix.setLength(0)
                } else {
                    if (hide && line.length < 65_536) masked.set(line.length)
                    appendOutput(character)
                }
            }
        }
        private fun appendOutput(character: Char) {
            if (line.length < 65_536) line.append(character) else oversized = true
        }
        private fun flushLine(endOfLine: Boolean = true) {
            val raw = line.toString()
            output.write(when {
                oversized -> "[Long content omitted]"
                sensitive || (atIndent && scalarIndent != null) -> "[REDACTED]"
                else -> redactLine(raw)
            })
            line.setLength(0); masked.clear(); oversized = false
            if (endOfLine) {
                inspectCode('\n')
                inUrl = false; urlPrefix.setLength(0)
                // A newline resolves a possible single-quote close, but a text-part boundary
                // does not: the next adjacent character may be YAML's doubled-quote escape.
                if (singleQuotePending) { quoted = null; singleQuotePending = false }
                fence?.let {
                    if (it.endLine()) {
                        fence = null
                        codeLength = 0; codeRun = 0
                        if (it.length >= 3) scalarIndent = null
                    }
                }
                indent = 0; atIndent = true; continuation = false
                field.setLength(0); pem.setLength(0)
                sensitive = privateKey || quoted != null || awaitingValue || fence != null
            }
        }
        private fun inspectCode(character: Char) {
            // Outside code, a backslash escapes the next character. Inside code it is
            // literal: even a backslash immediately before an exact closing run cannot
            // extend that span. Keep this state across adjacent parts and output caps.
            if (codeEscaped) { codeEscaped = false; return }
            if (character == '`') {
                if (codeRun < Int.MAX_VALUE) codeRun++
                return
            }
            // Only a complete run can open or end a span. Part/output boundaries do neither.
            if (codeRun > 0) {
                if (codeLength == 0) codeLength = codeRun
                else if (codeRun == codeLength && codeRun < Int.MAX_VALUE) codeLength = 0
                codeRun = 0
            }
            codeEscaped = codeLength == 0 && character == '\\'
            if (awaitingValue && labelCodeLength > 0 && codeLength == 0) labelCodeLength = 0
        }
        private fun inspect(character: Char) {
            inspectCode(character)
            if (atIndent) {
                if (character == ' ' || character == '\t') {
                    if (indent < Int.MAX_VALUE) indent++
                } else {
                    atIndent = false
                    scalarIndent?.let {
                        continuation = indent > it
                        if (!continuation) scalarIndent = null
                    }
                }
            }
            fence?.let {
                sensitive = true
                if (it.accept(character)) return
                // A confirmed inline close (or a short tilde scalar) releases this character
                // to field scanning, so another credential on the same line is still found.
                fence = null
                codeLength = 0; codeRun = 0
                continuation = false; field.setLength(0)
            }
            appendWindow(pem, character)
            // Incomplete or unfamiliar PEM headers are conservatively private until a complete
            // end marker. No body is released merely because the header exceeded a buffer.
            if (character == 'N' && pem.endsWith("-----BEGIN")) privateKey = true
            if (privateKey) {
                sensitive = true
                if (character == '-' && PEM_END.containsMatchIn(pem)) privateKey = false
                return
            }
            if (quoted != null) {
                sensitive = true
                if (quoted == '\'') {
                    if (singleQuotePending) {
                        singleQuotePending = false
                        if (character == '\'') return
                        quoted = null; field.setLength(0)
                        // The character after a closing quote may begin another credential field.
                    } else {
                        if (character == '\'') singleQuotePending = true
                        return
                    }
                } else {
                    if (escaped) escaped = false
                    else if (character == '\\') escaped = true
                    else if (character == quoted) { quoted = null; field.setLength(0) }
                    return
                }
            }
            if (continuation) { sensitive = true; return }
            if (awaitingValue) {
                sensitive = true
                // A label-only span may end before its value. Do not split a longer run into
                // a label close and a new value opener; inspectCode resolves the full run.
                if (labelCodeLength > 0 && character == '`') return
                if (character.isWhitespace()) return
                if (labelClosing.isNotEmpty()) {
                    if (character == labelClosing[0]) {
                        labelClosing = labelClosing.drop(1)
                        return
                    }
                    // A value can itself be styled inside a wider bold/code span. Only consume
                    // the exact pending label suffix; a different marker begins the value.
                    labelClosing = ""
                }
                awaitingValue = false
                field.setLength(0)
                if (labelCodeLength > 0) {
                    // The code span began before the label, so this character is already
                    // inside its value. A mismatched partial close cannot shorten that span.
                    fence = CredentialFence('`', enclosingLength = labelCodeLength)
                    labelCodeLength = 0
                    scalarIndent = valueIndent
                    fence!!.accept(character)
                    return
                }
                if (character in "\"'") {
                    quoted = character; escaped = false; singleQuotePending = false
                    return
                }
                // YAML plain scalars and |/> blocks both consume more-indented lines.
                scalarIndent = valueIndent
                if (character == '`' || character == '~') {
                    fence = CredentialFence(character)
                    return
                }
            }
            // Normalize only the recognition window, never output. Arbitrarily long whitespace
            // between a field name and ':' must not erase the pending field name.
            val normalized = if (character.isWhitespace()) ' ' else character
            if (normalized != ' ' || field.lastOrNull() != ' ') appendWindow(field, normalized)
            if (character in ":=：" || character.isWhitespace()) {
                val match = CREDENTIAL.find(field)
                if (match != null && match.range.last == field.length - 1) {
                    sensitive = true; awaitingValue = true; valueIndent = indent
                    scalarIndent = null
                    // CREDENTIAL starts at the label, leaving its adjacent opening wrappers in
                    // the bounded window. Consume only their still-unclosed reversed suffix.
                    val opening = field.substring(0, match.range.first).takeLastWhile { it in "*_`" }
                    val closing = opening.reversed()
                    val consumed = match.groups[2]?.value.orEmpty().filter { it in "*_`" }
                    labelClosing = (if (closing.startsWith(consumed)) closing.drop(consumed.length) else "")
                        .filter { it != '`' }
                    labelCodeLength = codeLength
                    field.setLength(0)
                }
            }
        }
        private fun appendWindow(window: StringBuilder, character: Char) {
            if (window.length == 128) window.deleteCharAt(0)
            window.append(character)
        }
        private fun redactLine(input: String): String {
            // Find token and encoded-data boundaries on the original line as well. Masking
            // a substring must not fragment a larger protected value into visible pieces.
            for (match in TOKEN.findAll(input)) masked.set(match.range.first, match.range.last + 1)
            for (match in BINARY.findAll(input)) {
                if (masked.nextSetBit(match.range.first) in match.range) {
                    masked.set(match.range.first, match.range.last + 1)
                }
            }
            var text = if (masked.isEmpty) input else buildString {
                var start = 0
                var hidden = masked.nextSetBit(start)
                while (hidden >= 0) {
                    append(input, start, hidden)
                    append("[REDACTED]")
                    start = masked.nextClearBit(hidden)
                    hidden = masked.nextSetBit(start)
                }
                append(input, start, input.length)
            }
            text = BINARY.replace(text, "[Encoded content omitted]")
            return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("![", "[Image omitted] [")
        }
    }
    /** Constant-space Markdown delimiters, including over-limit lines and split runs.
     * Inline code closes on an exact backtick run; fenced blocks close on a line-only run.
     * Unlike a rendering parser, an unclosed sensitive span never falls back to literal text.
     */
    private class CredentialFence(private val marker: Char, enclosingLength: Int = 0) {
        var length = maxOf(1, enclosingLength)
            private set
        private var opening = enclosingLength == 0
        private var openingRun = enclosingLength == 0
        private var inline = enclosingLength > 0
        private var closingLength = 0
        private var leadingSpaces = 0
        private var trailingSpace = false
        private var closingValid = true

        fun accept(character: Char): Boolean {
            if (openingRun) {
                if (character == marker) {
                    if (length < Int.MAX_VALUE) length++
                    return true
                }
                openingRun = false
                if (length < 3) {
                    if (marker != '`') return false
                    inline = true
                }
            }
            if (inline) {
                if (character == marker) {
                    if (closingLength < Int.MAX_VALUE) closingLength++
                } else {
                    if (closingLength == length && length < Int.MAX_VALUE) return false
                    closingLength = 0
                }
            } else if (!opening && closingValid) {
                when {
                    closingLength == 0 && character == ' ' -> {
                        leadingSpaces++
                        if (leadingSpaces > 3) closingValid = false
                    }
                    character == marker && !trailingSpace -> {
                        if (closingLength < Int.MAX_VALUE) closingLength++
                    }
                    closingLength > 0 && character in " \t\r" -> trailingSpace = true
                    else -> closingValid = false
                }
            }
            return true
        }

        fun endLine(): Boolean {
            if (openingRun) {
                openingRun = false
                inline = marker == '`' && length < 3
            }
            if (inline) {
                val closed = closingLength == length && length < Int.MAX_VALUE
                closingLength = 0
                return closed
            }
            if (opening) {
                opening = false
                return length < 3 // One/two tildes remain a plain scalar.
            }
            val closed = closingValid && closingLength >= length && length < Int.MAX_VALUE
            closingLength = 0; leadingSpaces = 0; trailingSpace = false; closingValid = true
            return closed
        }
    }
    override fun toString() = "ExportRedactor([REDACTED])"
    companion object {
        private val PEM_END = Regex("-----END [A-Z0-9 ]+-----$")
        private val CREDENTIAL = Regex("(?i)(api[ _-]?key|access[ _-]?token|refresh[ _-]?token|id[ _-]?token|client[ _-]?secret|password|passwd|authorization|cookie|credential|secret|密钥|密码|令牌|凭据|(?<![\\p{L}\\p{N}])token)([\\\"'\\s*_`]*)([:=：])|\\b(?:bearer|basic)\\s+")
        private val TOKEN = Regex("(?:\\b(?:sk-|gh[pousr]_|github_pat_|AIza)[A-Za-z0-9_-]+|\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)?)")
        private val URL_SCHEMES = listOf("https://", "http://", "data:", "file:", "content:")
        private val BINARY = Regex("[A-Za-z0-9+/=_-]{128,}")
    }
}
