package io.github.bytejuno.thetacore.entry

import android.content.Intent
import android.net.Uri
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.agent.ledger.DocumentLimits
import io.github.bytejuno.thetacore.chat.*

internal data class SharedContent(val text: String, val uris: List<Uri>)
internal data class SharedContentEventPayload(
    val sourcePackage: String,
    val mimeType: String,
    val title: String,
    val text: String,
)

internal fun buildSharedContentEventPayload(
    intent: Intent?,
    content: SharedContent,
    referrerHost: String?,
): SharedContentEventPayload {
    val mime = intent?.type.orEmpty().trim()
    val subject = intent?.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString().orEmpty().trim()
    val body = buildString {
        if (content.text.isNotBlank()) append(content.text.trim())
        if (content.uris.isNotEmpty()) {
            if (isNotEmpty()) append('\n')
            append("[attachments: ").append(content.uris.size).append(']')
        }
    }
    return SharedContentEventPayload(
        sourcePackage = referrerHost.orEmpty().trim(),
        mimeType = mime,
        title = subject,
        text = body,
    )
}
internal sealed interface SharedContentResult {
    data class Content(val value: SharedContent) : SharedContentResult
    data object Empty : SharedContentResult
    data object Invalid : SharedContentResult
}

/** No resolver calls, URI permission acquisition, HTML interpretation, or send admission here. */
internal fun parseSharedContent(intent: Intent?, ownPackage: String): SharedContentResult = try {
    if (intent?.action == Intent.ACTION_PROCESS_TEXT) {
        // Only import the selection as literal draft text. Ignore streams, wakeup flags and clipboard data.
        require(intent.type == "text/plain")
        val selection = requireNotNull(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT))
        require(selection.length in 1..32_000)
        val text = selection.toString()
        require(text.isNotBlank() && text.length <= 32_000 && '\u0000' !in text)
        SharedContentResult.Content(SharedContent(text, emptyList()))
    } else if (intent?.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) SharedContentResult.Empty
    else {
        requireNotNull(intent)
        val extra = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
        require(extra == null || extra.length <= 32_000)
        val text = extra?.toString().orEmpty()
        require(text.none { it == '\u0000' })
        val uris = mutableListOf<Uri>()
        @Suppress("DEPRECATION")
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val streams = intent.getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)
            require(streams == null || streams.size <= 8)
            streams?.forEach { uris += it as? Uri ?: error("Invalid stream") }
        } else {
            @Suppress("DEPRECATION")
            val stream = intent.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)
            if (stream != null) uris += stream as? Uri ?: error("Invalid stream")
        }
        intent.clipData?.let { clip ->
            require(clip.itemCount <= 8)
            repeat(clip.itemCount) { clip.getItemAt(it).uri?.let(uris::add) }
        }
        val unique = uris.distinct()
        require(unique.size <= MAX_USER_IMAGES_PER_MESSAGE + DocumentLimits.PER_MESSAGE)
        require(unique.all { safeSharedUri(it, ownPackage) })
        if (text.isBlank() && unique.isEmpty()) SharedContentResult.Empty
        else SharedContentResult.Content(SharedContent(text, unique))
    }
} catch (_: Exception) { SharedContentResult.Invalid }

internal fun safeSharedUri(uri: Uri, ownPackage: String): Boolean = uri.scheme == "content" &&
    uri.toString().length <= 4096 && !uri.authority.isNullOrBlank() &&
    '@' !in uri.authority.orEmpty() && uri.authority != ownPackage &&
    !uri.authority.orEmpty().startsWith("$ownPackage.") && uri.fragment == null

internal sealed interface SharedAttachment {
    data class Image(val value: PendingUserImage) : SharedAttachment
    data class Document(val value: ComposerDocument) : SharedAttachment
}

/** Atomic admission to an unsent composer, using the exact same bounded validators as pickers. */
internal suspend fun importSharedContent(
    content: SharedContent,
    draft: ChatComposerDraft,
    commit: (String, List<PendingUserImage>, List<ComposerDocument>) -> Unit = { text, images, documents ->
        draft.edit(text); draft.images = images; draft.documents = documents
    },
    load: suspend (Uri) -> SharedAttachment,
) {
    check(!draft.importing)
    val initialText = draft.input
    val initialVersion = draft.textVersion
    val text = listOf(initialText, content.text).filter { it.isNotBlank() }.joinToString("\n")
    require(text.length <= 32_000)
    draft.entryImporting = true
    try {
        val images = mutableListOf<PendingUserImage>()
        val documents = mutableListOf<ComposerDocument>()
        for (uri in content.uris) when (val loaded = load(uri)) {
            is SharedAttachment.Image -> { images += loaded.value; require(draft.images.size + images.size <= MAX_USER_IMAGES_PER_MESSAGE) }
            is SharedAttachment.Document -> { documents += loaded.value; require(draft.documents.size + documents.size <= DocumentLimits.PER_MESSAGE) }
        }
        // A second surface may have edited while provider IO was pending. Never replace that edit.
        check(draft.input == initialText && draft.textVersion == initialVersion)
        val mergedImages = draft.images + images
        val mergedDocuments = draft.documents + documents
        // An already-launched picker may finish while a different attachment is loading.
        // Recheck both totals together, with no suspension before atomic draft admission.
        require(mergedImages.size <= MAX_USER_IMAGES_PER_MESSAGE)
        require(mergedDocuments.size <= DocumentLimits.PER_MESSAGE)
        commit(text, mergedImages, mergedDocuments)
    } finally { draft.entryImporting = false }
}
