package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import io.github.bytejuno.thetacore.plugin.sharedBlobBytes

/** Shared SDK media and legacy session attachments use the same default chat loader. */
internal fun readChatMedia(service: HostToolExecutionService, sessionId: String, blobId: String): ByteArray? =
    sharedBlobBytes(service, blobId)
        ?: requireNotNull(service.sessionStore).privateImages.readUserImage(sessionId, blobId)
