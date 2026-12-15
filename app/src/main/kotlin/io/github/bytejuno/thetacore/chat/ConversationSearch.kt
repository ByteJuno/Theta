package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.SessionGroupFilter
import io.github.bytejuno.thetacore.agent.ledger.SessionMetadataStore
import io.github.bytejuno.thetacore.agent.run.HistoryMatch
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal class ConversationMatch(val preview: SessionPreview, val number: Int, val hit: HistoryMatch)
internal class ConversationJump(val hit: HistoryMatch, val page: ChatState, val query: String)
internal class ConversationResults(
    val items: List<ConversationMatch>,
    val scanned: Int,
    val complete: Boolean = false,
    val limited: Boolean = false,
    val partial: Boolean = false,
)

internal typealias SearchConversations = (SessionGroupFilter, String) -> Flow<ConversationResults>
internal typealias OpenConversationMatch = (SessionGroupFilter, String, HistoryMatch) -> Unit

/** Work in drawer order, keeping only the newest matching message from each visible chat.
 * No owner gate or session handle survives a page. Failed reads never imply zero matches. */
internal fun conversationSearch(scope: SessionGroupFilter, query: String,
    metadata: suspend () -> SessionMetadataStore): Flow<ConversationResults> = flow {
    val needle = query.trim()
    require(needle.length in 1..512)
    val store = metadata()
    val context = currentCoroutineContext()
    val found = mutableListOf<ConversationMatch>()
    val seen = mutableSetOf<String>()
    var before: String? = null
    var partial = false
    fun result(done: Boolean = false, limited: Boolean = false) =
        ConversationResults(found.toList(), seen.size, done, limited, partial)
    do {
        context.ensureActive()
        val page = store.page(before, limit = 16, groupFilter = scope)
        for (preview in page.sessions) {
            context.ensureActive()
            if (!seen.add(preview.sessionId)) continue
            val hit = try {
                store.latestMessageMatch(preview.sessionId, needle, scope) { context.ensureActive() }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { partial = true; null }
            if (hit != null) {
                found += ConversationMatch(preview, seen.size, hit)
                if (found.size == 100) {
                    emit(result(done = true, limited = true))
                    return@flow
                }
                emit(result())
            }
        }
        if (!page.hasMore) break
        check(page.cursor != null && page.cursor != before)
        before = page.cursor
        emit(result())
    } while (true)
    emit(result(done = true))
}.flowOn(Dispatchers.IO).conflate()
