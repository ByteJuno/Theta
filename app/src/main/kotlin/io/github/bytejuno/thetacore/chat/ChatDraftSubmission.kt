package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R

/** Coordinate send admission with atomic sharing without holding SQLite during validation. */
internal suspend fun ChatSessionOwner.withDraftSubmission(draft: ChatDraftReceipt?, text: String,
    action: suspend () -> Unit) {
    val reservation = draft?.let {
        requireNotNull(composerStore).reserveSubmission(it.sessionId, it.consumption(text.isNotBlank()))
    }
    try { action() } finally { reservation?.close() }
}

/** A shortcut owns only its own text. Never acknowledge or replace the user's unfinished message. */
internal fun ChatComposerDraft.acceptWakeupText(text: String, sendNow: Boolean, send: (String) -> Unit): Boolean {
    if (text.isBlank()) return false
    if (sendNow && text.length <= 32_000) {
        send(text)
        return true
    }
    appendDraftText(text)
    return false
}

internal fun ChatComposerDraft.appendDraftText(text: String) {
    if (text.isBlank()) return
    val merged = if (input.isEmpty()) text else input + '\n' + text
    if (merged.length > 32_000) {
        error = R.string.chat_wakeup_draft_full
    } else {
        edit(merged)
    }
}
