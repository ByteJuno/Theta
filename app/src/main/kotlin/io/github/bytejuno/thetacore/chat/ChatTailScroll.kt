package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.bytejuno.thetacore.agent.protocol.Role
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

/** A new page at the front changes the list size, but not the absolute end of history. */
internal fun appendedUserTurn(previousEnd: Long, current: ChatState): Boolean =
    !current.showingOlder && current.messageOffset + current.messages.size > previousEnd &&
        current.messages.lastOrNull()?.role == Role.USER

/** An item may be taller than the viewport. Scrolling just to its start loses the answer's last lines. */
internal suspend fun LazyListState.revealChatTail(animated: Boolean = false) {
    val last = layoutInfo.totalItemsCount - 1
    if (last < 0 || !canScrollForward) return
    if (animated) animateScrollToItem(last)
    else if (layoutInfo.visibleItemsInfo.lastOrNull()?.index != last) scrollToItem(last)
    val info = layoutInfo
    val end = info.visibleItemsInfo.lastOrNull() ?: return
    if (end.index != info.totalItemsCount - 1) return
    val remaining = end.offset + end.size + info.afterContentPadding - info.viewportEndOffset
    if (remaining > 0) scrollBy(remaining.toFloat())
}

/** Scroll input, not a text reflow or a taller keyboard, releases the live edge. */
internal class ChatTailAnchor : NestedScrollConnection {
    var following by mutableStateOf(true)

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y > 0f) following = false
        return Offset.Zero
    }
}

internal fun chatViewportFollowDelta(previous: Int, current: Int, following: Boolean, scrolling: Boolean): Int =
    if (following && !scrolling && current > 0 && previous > current) previous - current else 0
