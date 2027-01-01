package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.InvocationLedger
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.protocol.MediaContentReader
import io.github.bytejuno.thetacore.agent.protocol.blobRef
import io.github.bytejuno.thetacore.screen.ScreenModelMedia
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import io.github.bytejuno.thetacore.plugin.sharedBlobBytes

/** Shared SDK media and legacy session attachments use the same default chat loader. */
internal fun readChatMedia(service: HostToolExecutionService, sessionId: String, blobId: String): ByteArray? =
    sharedBlobBytes(service, blobId)
        ?: requireNotNull(service.sessionStore).privateImages.readUserImage(sessionId, blobId)

/** Resolve only the selected session's completed capture, never a shared or user attachment. */
internal fun readChatScreenFrame(ledger: InvocationLedger?, state: ChatState, record: InvocationRecord): ByteArray? {
    if (state.records[record.callId] != record || !record.isObservationFrame(state)) return null
    val frame = record.result?.output?.media?.singleOrNull() ?: return null
    return ScreenModelMedia(ledger, record.input.sessionId, MediaContentReader { null }).reader.read(
        blobRef(frame.id, frame.mimeType, frame.sizeBytes))
}
