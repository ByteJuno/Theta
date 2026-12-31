package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import java.util.UUID

internal data class ChatForkPoint(val sessionId: String, val revision: Long, val index: Long, val role: Role,
    val project: SessionGroup? = null)

internal fun chatForkPoint(state: ChatState, message: Message): ChatForkPoint? {
    val index = state.messages.indexOfFirst { it === message }
    if (index < 0 || message.role !in setOf(Role.USER, Role.ASSISTANT)) return null
    return state.sessionId?.let { ChatForkPoint(it, state.historyRevision, state.messageOffset + index, message.role, state.currentGroup) }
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
    var user = -1
    for (index in 0..selected) if (messages[index].role == Role.USER) user = index
    require(user >= 0)
    require(edited == null || point.role == Role.USER && edited.length <= 32_000)
    val original = messages[user]
    val input = if (edited == null) original else message(Role.USER, *original.parts.map { part ->
        if (part is ContentPart.Text) textPart(replaceDocumentMessageText(part.text, edited)) else part
    }.let { parts -> if (parts.none { it is ContentPart.Text }) listOf(textPart(edited)) + parts else parts }.toTypedArray())
    require(input.parts.any { it !is ContentPart.Text || it.text.isNotBlank() })
    val retained = object : AbstractList<Message>() {
        override val size = if (point.role == Role.ASSISTANT) selected else user + 1
        override fun get(index: Int): Message {
            if (index !in indices) throw IndexOutOfBoundsException(index.toString())
            return if (index == user && point.role == Role.USER) input else messages[index]
        }
    }
    return importChatPrefix(source, host, retained) { target ->
        val chain = target.chatTaskChainId()
        val context = ChatTaskContext(chain, input.parts.filterIsInstance<ContentPart.Text>()
            .joinToString("\n") { it.text }.trim().ifEmpty { IMAGE_ONLY_GOAL_FALLBACK }, user,
            source.chatSummaryWindow(), source.chatContextWindow())
        val identity = RunIdentity(chain, target.sessionId, UUID.randomUUID().toString())
        target.appendChatFork(retained, identity, context, source, editedInput = edited != null)
        identity
    }
}

/** Include the selected answer, with no task admission or replay of its preceding tools. */
internal fun createReplyBranch(source: SqliteRunHistory, host: HostToolExecutionService, point: ChatForkPoint): String {
    check(source.sessionId == point.sessionId && source.revision() == point.revision)
    val messages = source.runSnapshot().messages
    require(point.role == Role.ASSISTANT && point.index in 0 until messages.size.toLong())
    val retained = messages.subList(0, point.index.toInt() + 1)
    require(retained.last().hasAnswerBody() && retained.any { it.role == Role.USER })
    return importChatPrefix(source, host, retained) { target ->
        target.appendReplyBranch(retained, source)
        target.sessionId
    }
}

private fun <T> importChatPrefix(source: SqliteRunHistory, host: HostToolExecutionService,
    retained: List<Message>, commit: (SqliteRunHistory) -> T): T {
    val store = requireNotNull(host.sessionStore)
    val id = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
    try {
        store.createHistory(id).use { target ->
            store.sessionMetadata.characters.inherit(source.sessionId, id)
            for (batch in chatForkBatches(retained)) store.copyChatForkContent(source.sessionId, id, batch, host.ledger::get)
            return commit(target)
        }
    } catch (error: Exception) {
        // A rejected content import must not leave a visible empty chat or attachment roots.
        // Uncertain storage cannot be opened here; preserve it for cold recovery instead.
        try {
            val empty = store.openHistory(id).use { it.revision() == 0L }
            if (empty) host.ledger.deleteSession(id)
        } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
        throw error
    }
}

internal fun messageCopyText(message: Message): String = message.parts.filterIsInstance<ContentPart.Text>()
    .joinToString("\n") { if (message.role == Role.USER) documentMessagePresentation(it.text).text else it.text }
