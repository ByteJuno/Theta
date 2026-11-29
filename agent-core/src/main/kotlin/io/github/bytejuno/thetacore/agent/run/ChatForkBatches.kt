package io.github.bytejuno.thetacore.agent.run

import io.github.bytejuno.thetacore.agent.protocol.*

/** One message or complete call/result pair at a time, including for read-through histories.
 * Never collect the prefix or split a protocol transaction to fit the runtime ceiling. */
fun chatForkBatches(messages: List<Message>): Sequence<List<Message>> = sequence {
    var index = 0
    while (index < messages.size) {
        val first = messages[index++]
        val batch = if (first.parts.any { it is ContentPart.ToolCall }) {
            require(index < messages.size) { "Unpaired fork calls" }
            listOf(first, messages[index++])
        } else listOf(first)
        yield(freezeMessages(batch).also(::validateHistory))
    }
}
