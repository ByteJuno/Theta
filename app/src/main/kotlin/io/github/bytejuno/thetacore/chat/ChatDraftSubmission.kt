package io.github.bytejuno.thetacore.chat

/** Coordinate send admission with atomic sharing without holding SQLite during validation. */
internal suspend fun ChatSessionOwner.withDraftSubmission(draft: ChatDraftReceipt?, text: String,
    action: suspend () -> Unit) {
    val reservation = draft?.let {
        requireNotNull(composerStore).reserveSubmission(it.sessionId, it.consumption(text.isNotBlank()))
    }
    try { action() } finally { reservation?.close() }
}
