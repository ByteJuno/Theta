package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.ledger.SESSION_TITLE_LIMIT
import io.github.bytejuno.thetacore.agent.protocol.*
import java.io.Writer
import java.time.Instant

/** Writes chronological batches directly to a caller-owned buffered writer. */
fun exportSessionMarkdown(history: SqliteRunHistory, title: String?, output: Writer,
    redactor: ExportRedactor, exportedAt: Instant = Instant.now(), checkCancelled: () -> Unit = {},
    toolStatus: (String) -> String? = { null }, exportText: (String) -> String = { it }) {
    val stream = redactor.stream(output)
    fun body(parts: Sequence<String>) { checkCancelled(); stream.block(parts); output.write("\n\n") }
    fun body(text: String) = body(sequenceOf(text))
    val titleParts = title?.let { sequenceOf(it) } ?: history.firstExportUserMessage()?.parts
        ?.asSequence()?.filterIsInstance<ContentPart.Text>()?.map { exportText(it.text) } ?: emptySequence()
    val titleLimit = if (title == null) SESSION_PREVIEW_CHARACTERS else SESSION_TITLE_LIMIT
    output.write("# ${redactor.title(titleParts, titleLimit)}\n\n")
    output.write("Exported: $exportedAt\n\n")
    output.write("> Redacted export. Tool arguments/results, URLs, attachments and long content are omitted.\n\n")
    history.exportBatches { messages ->
        checkCancelled()
        for (message in messages) {
            if (message.role !in setOf(Role.USER, Role.ASSISTANT, Role.TOOL)) continue
            output.write("## ${when (message.role) { Role.USER -> "User"; Role.ASSISTANT -> "Assistant"; else -> "Tool" }}\n\n")
            var index = 0
            while (index < message.parts.size) {
                val part = message.parts[index++]
                when (part) {
                is ContentPart.Text -> if (message.role != Role.TOOL) {
                    val first = index - 1
                    while (index < message.parts.size && message.parts[index] is ContentPart.Text) index++
                    body((first until index).asSequence().map { exportText((message.parts[it] as ContentPart.Text).text) })
                }
                is ContentPart.Opaque -> Unit
                is ContentPart.Reasoning -> part.summary?.let { output.write("### Reasoning summary\n\n"); body(it) }
                is ContentPart.ToolCall -> { output.write("Tool call: "); body(part.name)
                    toolStatus(part.binding.callId)?.let { output.write("Status: "); body(it) } }
                is ContentPart.ToolResult -> { output.write("Tool result: ")
                    body(toolStatus(part.callId) ?: if (part.isError) "failed" else "completed") }
                is ContentPart.Media -> output.write("[Attachment omitted]\n\n")
                }
            }
        }
    }
    output.flush()
}
