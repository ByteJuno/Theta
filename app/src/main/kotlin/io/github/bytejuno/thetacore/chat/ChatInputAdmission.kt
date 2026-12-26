package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import java.util.UUID

internal fun SqliteRunHistory.checkChatAdmission(host: HostToolExecutionService) {
    check(!hasPendingIntent() && pendingStep(host.ledger) == null)
    val previous = chatRecoveryIdentity()
    check(previous?.unattended != true)
    if (retryReconciliation() != null || checkpointInfo()?.kind in setOf("PAUSED", "CONTINUATION"))
        check(previous != null)
}

internal fun buildUserInputMessage(text: String, media: List<ContentPart>): Message {
    val parts = buildList {
        if (text.isNotBlank()) add(textPart(text))
        addAll(media)
    }
    return message(Role.USER, *parts.toTypedArray())
}

internal fun SqliteRunHistory.appendUserInput(text: String, media: List<ContentPart>, draft: ChatDraftReceipt? = null,
    hasTypedText: Boolean = text.isNotBlank(), unattended: Boolean = false, modelRoute: ChatModelRoute? = null): RunIdentity {
    val chain = chatTaskChainId()
    if (chatContext() == null) saveChatContext(ChatTaskContext(chain, text.trim().ifEmpty { IMAGE_ONLY_GOAL_FALLBACK },
        Math.toIntExact(page(null, 1).totalMessages), chatSummaryWindow(), chatContextWindow()))
    val identity = RunIdentity(chain, sessionId, UUID.randomUUID().toString(), unattended = unattended)
    appendChatInput(revision(), buildUserInputMessage(text, media), identity, draft?.consumption(hasTypedText), modelRoute)
    return identity
}

/** Use the provider-compatible input slot without consuming a draft or impersonating a typed turn. */
internal fun SqliteRunHistory.appendTaskEvent(event: SessionWakeupEvent): RunIdentity {
    require(event.sessionId == sessionId)
    val chain = chatTaskChainId()
    val prior = chatContext()
    if (prior == null) saveChatContext(ChatTaskContext(chain, event.label.ifBlank { event.kind.name },
        Math.toIntExact(page(null, 1).totalMessages), chatSummaryWindow(), chatContextWindow()))
    val identity = RunIdentity(chain, sessionId, UUID.randomUUID().toString(), unattended = false)
    val input = message(Role.USER, textPart(event.taskPayload()), taskEventId = event.id)
    appendChatInput(revision(), input, identity, modelRoute = prior?.modelRoute)
    return identity
}
