package io.github.bytejuno.thetacore.chat

/** Coordinate send admission with atomic sharing without holding SQLite during validation. */
internal suspend fun ChatSessionOwner.withDraftSubmission(draft: ChatDraftReceipt?, text: String,
    action: suspend () -> Unit) {
    val reservation = draft?.let {
        requireNotNull(composerStore).reserveSubmission(it.sessionId, it.consumption(text.isNotBlank()))
    }
    try { action() } finally { reservation?.close() }
}

/** Plugin text is independent of the composer and carries no draft-consumption receipt. */
internal fun ChatSessionOwner.sendPluginText(text: String) = send(text)
