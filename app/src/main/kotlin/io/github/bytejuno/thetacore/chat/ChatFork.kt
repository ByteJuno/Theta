package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import java.util.UUID

internal data class ChatForkPoint(val sessionId: String, val revision: Long, val index: Long, val role: Role)

internal fun chatForkPoint(state: ChatState, message: Message): ChatForkPoint? {
    val index = state.messages.indexOfFirst { it === message }
    if (index < 0 || message.role !in setOf(Role.USER, Role.ASSISTANT)) return null
    return state.sessionId?.let { ChatForkPoint(it, state.historyRevision, state.messageOffset + index, message.role) }
}

/** Copy the replayable prefix before the selected message, never a partial tool transaction.
 * Regeneration retains earlier tool results in the same turn; import never executes a tool. */
internal fun createChatFork(source: SqliteRunHistory, host: HostToolExecutionService,
    point: ChatForkPoint, edited: String?): RunIdentity {
    check(source.sessionId == point.sessionId && source.revision() == point.revision)
    val messages = source.runSnapshot().messages
    require(point.index in 0 until messages.size.toLong())
    val selected = point.index.toInt()
    require(messages[selected].role == point.role)
    val user = if (point.role == Role.USER) selected else (selected downTo 0).first { messages[it].role == Role.USER }
    require(edited == null || point.role == Role.USER && edited.length <= 32_000)
    val original = messages[user]
    val input = if (edited == null) original else message(Role.USER, *original.parts.map { part ->
        if (part is ContentPart.Text) textPart(replaceDocumentMessageText(part.text, edited)) else part
    }.let { parts -> if (parts.none { it is ContentPart.Text }) listOf(textPart(edited)) + parts else parts }.toTypedArray())
    require(input.parts.any { it !is ContentPart.Text || it.text.isNotBlank() })
    val store = requireNotNull(host.sessionStore)
    val id = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
    store.createHistory(id).use { target ->
        val retained = if (point.role == Role.ASSISTANT) messages.subList(0, selected).toList()
            else messages.subList(0, user) + input
        validateHistory(retained)
        store.copyChatForkContent(source.sessionId, id, retained)
        val chain = target.chatTaskChainId()
        val context = ChatTaskContext(chain, input.parts.filterIsInstance<ContentPart.Text>()
            .joinToString("\n") { it.text }.trim().ifEmpty { IMAGE_ONLY_GOAL_FALLBACK }, user,
            source.chatSummaryWindow(), source.chatContextWindow())
        val identity = RunIdentity(chain, id, UUID.randomUUID().toString())
        target.appendChatFork(retained, identity, context)
        return identity
    }
}

internal fun messageCopyText(message: Message): String = message.parts.filterIsInstance<ContentPart.Text>()
    .joinToString("\n") { if (message.role == Role.USER) documentMessagePresentation(it.text).text else it.text }

