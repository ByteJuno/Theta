package io.github.bytejuno.thetacore.chat

import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.agent.ledger.DocumentLimits
import io.github.bytejuno.thetacore.plugin.validPromptUnicode
import java.util.UUID

internal const val COMPOSER_TEXT_LIMIT = 32_000

/** Shared only by live windows of one draft. Never put clipboard-sized text into a Bundle. */
internal class ComposerTextReview(private val version: String, private val original: String, proposed: String) {
    var text by mutableStateOf(proposed.takeIf { it.length <= DocumentLimits.CHARACTERS }.orEmpty())
        private set
    var rejected by mutableStateOf(proposed.length > DocumentLimits.CHARACTERS)
        private set
    private val valid by derivedStateOf { !rejected && text.isNotBlank() && '\u0000' !in text && validPromptUnicode(text) }

    fun change(value: String) {
        rejected = value.length > DocumentLimits.CHARACTERS
        // Keep any work in the sheet, but block both actions after a rejected paste.
        if (!rejected) text = value
    }

    fun current(draft: ChatComposerDraft) = draft.review === this && draft.textVersion == version && draft.input == original

    fun canApplyTo(draft: ChatComposerDraft, asDocument: Boolean): Boolean {
        if (!current(draft) || draft.importing || !valid) return false
        return if (asDocument) draft.documents.size < DocumentLimits.PER_MESSAGE && text.length <= DocumentLimits.CHARACTERS
            else text.length <= COMPOSER_TEXT_LIMIT
    }

    fun document() = ComposerDocument(UUID.randomUUID().toString(), "paste.txt", "text/plain",
        text.toByteArray(Charsets.UTF_8).size.toLong(), text)
}
