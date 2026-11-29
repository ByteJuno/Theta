package io.github.bytejuno.thetacore.agent.run

import java.io.StringWriter
import java.io.Writer

/** Export-scoped filtering. Original text is inspected before title compaction or markup escaping. */
class ExportRedactor(secrets: Collection<String> = emptyList()) {
    private val secrets = secrets.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
    fun text(input: String): String = StringWriter().also { write(input, it) }.toString()
    fun write(input: String, output: Writer) { stream(output).block(sequenceOf(input)) }
    internal fun stream(output: Writer) = Stream(output)

    internal fun title(parts: Sequence<String>): String {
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
        return compactSessionPreview(sequenceOf(prefix.toString())).ifEmpty { "Conversation" }
    }

    /** One stream per document body: credential/PEM context survives part and message boundaries. */
    internal inner class Stream(private val output: Writer) {
        private var privateKey = false
        private var awaitingValue = false
        private var quoted: Char? = null
        private var escaped = false
        private var blockIndent: Int? = null
        private val pending = StringBuilder()
        private val line = StringBuilder()
        private var oversized = false

        fun block(parts: Sequence<String>) {
            for (part in parts) {
                for (character in part) {
                    pending.append(character)
                    drainSecret(final = false)
                }
                // An opaque over-limit part must not swallow the next readable text block.
                if (oversized) { flushLine(); output.write("\n") }
            }
            drainSecret(final = true)
            flushLine()
        }

        // Match configured secrets before splitting lines; adjacent text parts are a continuous input.
        // Retained memory is bounded by one line plus the longest configured secret.
        private fun drainSecret(final: Boolean) {
            while (pending.isNotEmpty()) {
                val prefix = secrets.any { it.startsWith(pending) }
                if (prefix && !final) return
                val exact = secrets.firstOrNull { pending.startsWith(it) }
                when {
                    exact != null -> { emit("[REDACTED]"); pending.delete(0, exact.length) }
                    prefix -> { emit("[REDACTED]"); pending.setLength(0) }
                    else -> { accept(pending[0]); pending.deleteCharAt(0) }
                }
            }
        }
        private fun emit(text: String) { for (character in text) accept(character) }
        private fun accept(character: Char) {
            if (character == '\n') { flushLine(); output.write("\n") }
            else if (line.length < 65_536) line.append(character)
            else oversized = true
        }
        private fun flushLine() {
            val raw = line.toString()
            val safe = redactLine(raw)
            output.write(if (oversized) "[Long content omitted]" else safe)
            line.setLength(0); oversized = false
        }
        private fun closeQuote(text: String, start: Int = 0) {
            for (i in start until text.length) {
                val character = text[i]
                if (escaped) escaped = false
                else if (character == '\\') escaped = true
                else if (character == quoted) { quoted = null; return }
            }
        }
        private fun value(text: String, indent: Int) {
            val rest = text.trimStart()
            when {
                rest.isEmpty() -> awaitingValue = true
                rest.first() in "\"'" -> { quoted = rest.first(); escaped = false; closeQuote(rest, 1) }
                rest.matches(Regex("[|>][+-]?[0-9]?\\s*")) -> blockIndent = indent
            }
        }
        private fun redactLine(input: String): String {
            if (input.contains("-----BEGIN") && input.contains("PRIVATE KEY-----")) privateKey = true
            if (privateKey) {
                if (input.contains("-----END") && input.contains("PRIVATE KEY-----")) privateKey = false
                return "[REDACTED]"
            }
            if (quoted != null) { closeQuote(input); return "[REDACTED]" }
            val indent = input.takeWhile { it == ' ' || it == '\t' }.length
            blockIndent?.let {
                if (input.isBlank() || indent > it) return "[REDACTED]"
                blockIndent = null
            }
            if (awaitingValue) {
                if (input.isNotBlank()) { awaitingValue = false; value(input, indent) }
                return "[REDACTED]"
            }
            CREDENTIAL.find(input)?.let {
                value(input.substring(it.range.last + 1), indent)
                return "[REDACTED]"
            }
            var text = TOKEN.replace(input, "[REDACTED]")
            text = URL.replace(text, "[URL omitted]")
            text = BINARY.replace(text, "[Encoded content omitted]")
            return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("![", "[Image omitted] [")
        }
    }
    override fun toString() = "ExportRedactor([REDACTED])"
    companion object {
        private val CREDENTIAL = Regex("(?i)(?:api[ _-]?key|access[ _-]?token|refresh[ _-]?token|id[ _-]?token|client[ _-]?secret|password|passwd|authorization|cookie|credential|secret|密钥|密码|令牌|凭据|\\btoken\\b)[\\\"'\\s]*[:=：]|\\b(?:bearer|basic)\\s+")
        private val TOKEN = Regex("(?:\\b(?:sk-|gh[pousr]_|github_pat_|AIza)[A-Za-z0-9_-]+|\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)?)")
        private val URL = Regex("(?i)(?:https?://|data:|file:|content:)[^\\s<>]+")
        private val BINARY = Regex("[A-Za-z0-9+/=_-]{128,}")
    }
}
