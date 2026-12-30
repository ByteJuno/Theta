package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.memory.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

internal data class MemoryNotice(val id: String = UUID.randomUUID().toString(), val sessionId: String,
    val label: Int, val preview: String, val before: MemoryEntry? = null, val after: MemoryEntry? = null,
    val blockKey: String? = null, val beforeBlock: MemoryBlock? = null, val afterBlock: MemoryBlock? = null)

/** Small process-owned queue. Undo refuses to overwrite a later user edit. */
internal class MemoryNotices {
    private val mutable = MutableStateFlow<List<MemoryNotice>>(emptyList())
    val events = mutable.asStateFlow()
    @Synchronized fun entry(session: String, before: MemoryEntry?, after: MemoryEntry?) {
        if (before == after) return
        val label = when { after == null -> R.string.memory_notice_deleted; before == null -> R.string.memory_notice_saved; else -> R.string.memory_notice_updated }
        publish(MemoryNotice(sessionId = session, label = label, preview = (after ?: before)?.content.orEmpty(), before = before, after = after))
    }
    @Synchronized fun block(session: String, key: String, before: MemoryBlock?, after: MemoryBlock?) {
        if (before == after) return
        publish(MemoryNotice(sessionId = session, label = R.string.memory_notice_block, preview = "",
            blockKey = key, beforeBlock = before, afterBlock = after))
    }
    private fun publish(notice: MemoryNotice) { mutable.value = (mutable.value + notice).takeLast(20) }
    @Synchronized fun dropForgotten(store: MemoryStore) {
        mutable.value = mutable.value.filterNot { notice ->
            listOfNotNull(notice.before?.content, notice.after?.content, notice.beforeBlock?.content, notice.afterBlock?.content)
                .any(store::suppresses)
        }
    }
    @Synchronized fun dismiss(id: String) { mutable.value = mutable.value.filterNot { it.id == id } }
    @Synchronized fun undo(id: String, store: MemoryStore): Boolean {
        val notice = mutable.value.firstOrNull { it.id == id } ?: return false
        val restored = if (notice.blockKey == null) store.restoreEntry(notice.after, notice.before)
            else store.restoreBlock(notice.blockKey, notice.afterBlock, notice.beforeBlock)
        if (restored) dismiss(id)
        return restored
    }
}
