package io.github.bytejuno.thetacore.entry

import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import java.security.MessageDigest

/** The last singleTop delivery can differ from the launch Intent supplied after recreation.
 * Keep it across configuration changes, but never put the prompt or automation flags in saved state. */
internal class PendingWakeup : ViewModel() {
    private var initialized = false
    var request by mutableStateOf<WakeupRequest?>(null, referentialEqualityPolicy())
        private set

    private var share: ShareDelivery? = null

    fun bindShare(state: Bundle?, intent: Intent, ownPackage: String, referrer: () -> String?): ShareDelivery? {
        if (state == null || !state.containsKey(IS_SHARE)) {
            share = ShareDelivery.parse(intent, ownPackage, referrer)
        } else if (!state.getBoolean(IS_SHARE)) {
            share = null
        } else {
            val expected = state.getByteArray(SHARE_DIGEST)
            // Android can hand us the launch Intent instead of the last singleTop delivery.
            val retained = share
            if (retained != null && retained.digest.contentEquals(expected)) return retained
            share = ShareDelivery.parse(intent, ownPackage, referrer)
                ?.takeIf { expected != null && it.digest.contentEquals(expected) }
                ?: ShareDelivery(null, null, expected)
        }
        return share
    }

    fun replace(next: WakeupRequest?) {
        initialized = true
        request = next
    }

    fun consume(expected: WakeupRequest?) {
        if (request === expected) request = null
    }

    fun save(state: Bundle) {
        state.putBoolean(IS_SHARE, share != null)
        state.putByteArray(SHARE_DIGEST, share?.digest)
        state.remove(PENDING_ID)
        state.remove(TEXT_DIGEST)
        val pending = request ?: return
        state.putInt(PENDING_ID, pending.id)
        pending.initialText?.let { state.putByteArray(TEXT_DIGEST, digest(it)) }
    }

    fun restore(state: Bundle, matchingIntent: Intent?) {
        if (initialized) {
            // Also respect a consumption that happened after the last saved state.
            replace(request?.let { WakeupRequest(it.id, it.initialText) })
            return
        }
        if (!state.containsKey(PENDING_ID)) return replace(null)
        val id = state.getInt(PENDING_ID)
        val expected = state.getByteArray(TEXT_DIGEST)
        val text = if (expected == null || matchingIntent == null) null else
            QuickEntryContract.extractWakeupRequest(matchingIntent, id)?.initialText
                ?.takeIf { digest(it).contentEquals(expected) }
        // A stale Intent must still open a blank chat, never continue the previous one.
        replace(WakeupRequest(id, text))
    }

    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

    private companion object {
        const val IS_SHARE = "quick_entry_is_share"
        const val SHARE_DIGEST = "quick_entry_share_digest"
        const val PENDING_ID = "pending_wakeup_id"
        const val TEXT_DIGEST = "pending_wakeup_text_digest"
    }
}

/** Null delivery means an assistant. Missing content permits a receipt lookup only. */
internal class ShareDelivery(
    val content: SharedContent?,
    val event: SharedContentEventPayload?,
    val digest: ByteArray?,
) {
    companion object {
        fun parse(intent: Intent, ownPackage: String, referrer: () -> String?): ShareDelivery? {
            if (intent.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_PROCESS_TEXT)) return null
            val content = (parseSharedContent(intent, ownPackage) as? SharedContentResult.Content)?.value
                ?: return ShareDelivery(null, null, null)
            val event = runCatching { buildSharedContentEventPayload(intent, content, referrer()) }
                .getOrNull() ?: return ShareDelivery(null, null, null)
            val hash = MessageDigest.getInstance("SHA-256")
            fun field(value: String) {
                val bytes = value.toByteArray()
                hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
                hash.update(bytes)
            }
            field(intent.action.orEmpty())
            field(event.sourcePackage)
            field(event.mimeType)
            field(event.title)
            field(content.text)
            content.uris.forEach { field(it.toString()) }
            return ShareDelivery(content, event, hash.digest())
        }
    }
}
