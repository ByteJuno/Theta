package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Message
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.automation.TaskToolGroup
import io.github.bytejuno.thetacore.chat.documentExportText
import kotlinx.serialization.json.*

internal data class ChildContextOptions(val readonly: Boolean, val fork: Boolean)

internal fun childContextOptions(args: JsonObject, tasks: JsonArray?, resumes: List<String?>): List<ChildContextOptions> {
    fun JsonObject.flag(name: String): Boolean? {
        val raw = get(name) ?: return null
        return requireNotNull((raw as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull) {
            "$name requires a boolean"
        }
    }
    val readonly = args.flag("readonly") ?: false
    val fork = args.flag("fork") ?: false
    return resumes.mapIndexed { index, resume ->
        val task = tasks?.getOrNull(index)?.jsonObject
        val taskRead = task?.flag("readonly") ?: false
        val share = task?.flag("fork") ?: fork
        require(!share || resume == null) { "fork is only available for a new child" }
        // A batch-wide restriction cannot be undone by an individual task.
        ChildContextOptions(readonly || taskRead, share)
    }
}

// Only immutable first-party identities are eligible. In particular, never trust a plugin's
// claimed risk or expose generic dispatch, browser JavaScript, MCP or terminal execution.
private val readOnlyChildKeys = listOf(TaskToolGroup.FILE_READ, TaskToolGroup.MEMORY_READ,
    TaskToolGroup.SKILLS, TaskToolGroup.DEVICE_READ, TaskToolGroup.SCREEN_READ, TaskToolGroup.CLOCK,
    TaskToolGroup.WEB).flatMapTo(mutableSetOf()) { group -> group.tools.map { "host/$it" } }

internal fun isReadOnlyChildKey(key: String) = key in readOnlyChildKeys

/** A portable conversation prefix. Do not copy provider replay tokens, private reasoning, tool
 * transactions, or session-local media IDs to another model. Keep whole, completed turns only. */
internal fun completedChildPrefix(messages: List<Message>, budget: Int = 48_000): List<Message> {
    val starts = messages.indices.filter { messages[it].role == Role.USER }
    val result = ArrayDeque<Message>()
    var remaining = budget
    // The last user turn belongs to the parent currently making the delegation call.
    for (index in starts.lastIndex - 1 downTo 0) {
        val user = messages[starts[index]]
        val reply = messages[starts[index + 1] - 1]
        if (user.taskEventId != null || reply.role != Role.ASSISTANT ||
            reply.parts.any { it is ContentPart.ToolCall }) continue
        fun visible(item: Message) = item.parts.filterIsInstance<ContentPart.Text>().joinToString("\n") { documentExportText(it.text) }
        val prompt = visible(user)
        val answer = visible(reply)
        if (prompt.isBlank() || answer.isBlank()) continue
        if (prompt.length + answer.length > remaining) break
        remaining -= prompt.length + answer.length
        result.addFirst(message(Role.ASSISTANT, textPart(answer)))
        result.addFirst(message(Role.USER, textPart(prompt)))
    }
    return result.toList()
}
