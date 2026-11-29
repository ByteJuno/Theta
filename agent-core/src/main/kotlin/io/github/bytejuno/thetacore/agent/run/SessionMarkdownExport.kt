package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*
import java.io.Writer
import java.time.Instant

/** Deliberately conservative: no replay, arguments, tool output, URLs or attachment contents.
 * Configured credentials are removed even when pasted without a label. Never log this object.
 */
class ExportRedactor(secrets: Collection<String> = emptyList()) {
    private val secrets = secrets.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
    fun text(input: String): String {
        val output = java.io.StringWriter()
        write(input, output)
        return output.toString()
    }
    /** Long conversations and multiline messages stream line by line, not into an export-sized buffer.
     * Huge individual lines are treated as opaque payloads. PEM bodies remain hidden across lines.
     */
    fun write(input: String, output: Writer) {
        var privateKey = false
        for ((index, line) in input.lineSequence().withIndex()) {
            if (index > 0) output.write("\n")
            if (line.contains("-----BEGIN") && line.contains("PRIVATE KEY-----")) privateKey = true
            if (privateKey) {
                output.write("[REDACTED]")
                if (line.contains("-----END") && line.contains("PRIVATE KEY-----")) privateKey = false
            } else output.write(redactLine(line))
        }
    }
    private fun redactLine(input: String): String {
        if (input.length > 65_536) return "[Long content omitted]"
        var text = input
        for (secret in secrets) text = text.replace(secret, "[REDACTED]")
        if (CREDENTIAL.containsMatchIn(text)) return "[REDACTED]"
        text = TOKEN.replace(text, "[REDACTED]")
        text = URL.replace(text, "[URL omitted]")
        text = BINARY.replace(text, "[Encoded content omitted]")
        // Disable embedded HTML/images; Markdown text and code remain readable.
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("![", "[Image omitted] [")
    }
    override fun toString() = "ExportRedactor([REDACTED])"
    companion object {
        private val CREDENTIAL = Regex("(?i)(?:api[ _-]?key|access[ _-]?token|refresh[ _-]?token|id[ _-]?token|client[ _-]?secret|password|passwd|authorization|cookie|credential|secret|密钥|密码|令牌|凭据|\\btoken\\b)[\\\"'\\s]*[:=：]|\\b(?:bearer|basic)\\s+\\S+")
        private val TOKEN = Regex("(?:\\b(?:sk-|gh[pousr]_|github_pat_|AIza)[A-Za-z0-9_-]+|\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)?)")
        private val URL = Regex("(?i)(?:https?://|data:|file:|content:)[^\\s<>]+")
        private val BINARY = Regex("[A-Za-z0-9+/=_-]{128,}")
    }
}

/** Writes chronological batches directly to a caller-owned buffered writer. */
fun exportSessionMarkdown(history: SqliteRunHistory, title: String, output: Writer,
    redactor: ExportRedactor, exportedAt: Instant = Instant.now(), checkCancelled: () -> Unit = {},
    toolStatus: (String) -> String? = { null }) {
    fun body(text: String) { checkCancelled(); redactor.write(text, output); output.write("\n\n") }
    output.write("# "); body(title.replace('\n', ' ').replace('\r', ' '))
    output.write("Exported: $exportedAt\n\n")
    output.write("> Redacted export. Tool arguments/results, URLs, attachments and long content are omitted.\n\n")
    history.exportBatches { messages ->
        checkCancelled()
        for (message in messages) {
            if (message.role !in setOf(Role.USER, Role.ASSISTANT, Role.TOOL)) continue
            output.write("## ${when (message.role) { Role.USER -> "User"; Role.ASSISTANT -> "Assistant"; else -> "Tool" }}\n\n")
            for (part in message.parts) when (part) {
                is ContentPart.Text -> if (message.role != Role.TOOL) body(part.text)
                is ContentPart.Reasoning -> part.summary?.let { output.write("### Reasoning summary\n\n"); body(it) }
                is ContentPart.ToolCall -> { output.write("Tool call: "); body(part.name)
                    toolStatus(part.binding.callId)?.let { output.write("Status: "); body(it) } }
                is ContentPart.ToolResult -> { output.write("Tool result: ")
                    body(toolStatus(part.callId) ?: if (part.isError) "failed" else "completed") }
                is ContentPart.Media -> output.write("[Attachment omitted]\n\n")
            }
        }
    }
    output.flush()
}
