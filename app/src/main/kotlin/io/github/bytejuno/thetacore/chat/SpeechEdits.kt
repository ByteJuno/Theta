package io.github.bytejuno.thetacore.chat

import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.voice.DictatedText
import io.github.bytejuno.thetacore.voice.appendDictation

internal class SpeechEdits(val append: (DictatedText) -> Unit = {}, val restore: (() -> Unit)? = null)

// Keep only the last correction in this window. Never serialize the original transcript.
private class Correction(val version: String, val prefix: String, val original: String, val suffix: String) {
    // A send receipt can clear the text before the storage layer advances its version.
    fun matches(draft: ChatComposerDraft) = draft.textVersion == version &&
        draft.input.length == prefix.length + suffix.length && draft.input.startsWith(prefix) && draft.input.endsWith(suffix)
}

@Composable
internal fun rememberSpeechEdits(
    draft: ChatComposerDraft, sessionId: String?, accepted: Long, writable: () -> Boolean,
): SpeechEdits = key(draft, sessionId, accepted) {
    var attached by remember { mutableStateOf(true) }
    var pending by remember { mutableStateOf<Correction?>(null) }
    val canEdit by rememberUpdatedState(writable)
    DisposableEffect(Unit) { onDispose { attached = false; pending = null } }
    fun ready() = attached && sessionId != null && !draft.importing && draft.review == null && canEdit()
    fun append(words: DictatedText) {
        if (!ready()) return
        val prefix = draft.input
        val result = appendDictation(prefix, words.edited)
        if (result.length > COMPOSER_TEXT_LIMIT) {
            draft.error = R.string.voice_draft_full
            return
        }
        if (result == prefix) return
        draft.edit(result)
        pending = if (words.corrected && words.original.isNotBlank() &&
            appendDictation(prefix, words.original).length <= COMPOSER_TEXT_LIMIT)
            Correction(draft.textVersion, prefix, words.original, result.substring(prefix.length)) else null
    }
    val undo = pending
    if (undo != null && !undo.matches(draft)) SideEffect {
        if (pending === undo) pending = null
    }
    val restore: (() -> Unit)? = if (undo != null && undo.matches(draft) && ready()) {
        {
            if (ready() && pending === undo && undo.matches(draft)) {
                pending = null
                draft.edit(appendDictation(undo.prefix, undo.original))
            }
        }
    } else null
    SpeechEdits(::append, restore)
}
