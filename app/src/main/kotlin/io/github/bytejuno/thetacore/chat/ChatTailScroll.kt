package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import io.github.bytejuno.thetacore.agent.protocol.Role
import kotlin.math.abs

private const val RELEASE_FOLLOW_SLOP_PX = 2f
private const val DISMISS_IME_DRAG_SLOP_PX = 8f
private const val ANIMATED_JUMP_PRE_SNAP_GAP = 8
private const val ANIMATED_JUMP_PRE_SNAP_OFFSET = 6

internal data class TailViewportSnapshot(
    val totalItems: Int,
    val lastIndex: Int,
    val lastBottom: Int,
    val afterPadding: Int,
)

/** A new page at the front changes the list size, but not the absolute end of history. */
internal fun appendedUserTurn(previousEnd: Long, current: ChatState): Boolean =
    !current.showingOlder && current.messageOffset + current.messages.size > previousEnd &&
        current.messages.lastOrNull()?.role == Role.USER

/** An item may be taller than the viewport. Scrolling just to its start loses the answer's last lines. */
internal suspend fun LazyListState.revealChatTail(animated: Boolean = false) {
    val last = layoutInfo.totalItemsCount - 1
    if (last < 0 || !canScrollForward) return
    if (animated) {
        if (last - firstVisibleItemIndex > ANIMATED_JUMP_PRE_SNAP_GAP) {
            scrollToItem((last - ANIMATED_JUMP_PRE_SNAP_OFFSET).coerceAtLeast(0))
        }
        animateScrollToItem(last)
    } else if (layoutInfo.visibleItemsInfo.lastOrNull()?.index != last) {
        scrollToItem(last)
    }
    val info = layoutInfo
    val end = info.visibleItemsInfo.lastOrNull() ?: return
    if (end.index != info.totalItemsCount - 1) return
    val remaining = end.offset + end.size + info.afterContentPadding - info.viewportEndOffset
    if (remaining > 0) {
        if (animated) animateScrollBy(remaining.toFloat()) else scrollBy(remaining.toFloat())
    }
}

/** Deliberate upward vertical scroll input, not reflow, horizontal swipes or 1px jitter, releases the live edge. */
internal class ChatTailAnchor(
    private val onUserVerticalDrag: () -> Unit = {},
) : NestedScrollConnection {
    var following by mutableStateOf(true)

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        val absY = abs(available.y)
        val absX = abs(available.x)
        if (available.y > RELEASE_FOLLOW_SLOP_PX && available.y > absX) {
            following = false
        }
        if (absY > DISMISS_IME_DRAG_SLOP_PX && absY > absX) {
            onUserVerticalDrag()
        }
        return Offset.Zero
    }
}

internal fun chatViewportFollowDelta(previous: Int, current: Int, following: Boolean, scrolling: Boolean): Int =
    if (following && !scrolling && current > 0 && previous > current) previous - current else 0
