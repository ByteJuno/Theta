package io.github.bytejuno.thetacore.entry

import android.net.Uri
import io.github.bytejuno.thetacore.chat.ChatComposerDrafts
import kotlinx.coroutines.delay

/** Recreation retries pending work; only a committed draft consumes a request. */
internal suspend fun importSharedContentOnce(content: SharedContent, drafts: ChatComposerDrafts,
    sessionId: String, requestId: String, load: suspend (Uri) -> SharedAttachment) {
    if (drafts.sharedImportSession(requestId) != null) return
    val draft = drafts[sessionId]
    while (draft.importing) delay(16)
    if (drafts.sharedImportSession(requestId) != null) return
    check(drafts.isLiveDraft(sessionId, draft))
    importSharedContent(content, draft, { text, images, documents ->
        drafts.commitSharedImport(sessionId, requestId, draft, text, images, documents)
    }, load)
}
