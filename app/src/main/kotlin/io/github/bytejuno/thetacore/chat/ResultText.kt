package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.chat.markdown.markdownOverflow

internal fun String.needsResultSlices(): Boolean = length > 4096 || count { it == '\n' || it == '\r' } > 256

// Each boundary depends on its own small window, not on the preceding pages. Even a jump to
// the end of a multi-megabyte receipt needs no whole-document scan or list of substrings.
private const val Stride = 256

internal fun String.resultSliceCount(): Int = if (isEmpty()) 0 else (length - 1) / Stride + 1

internal fun String.resultBoundary(index: Int): Int {
    if (index == 0) return 0
    if (index == resultSliceCount()) return length
    val end = index * Stride
    if (this[end] == '\n' && end + 1 < length) return end + 1
    for (i in end - 1 downTo end - 64) if (this[i] == '\n') return i + 1
    return if ((this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()) ||
        (this[end - 1] == '\r' && this[end] == '\n')) end - 1 else end
}

internal fun String.resultSlice(index: Int): String {
    val start = resultBoundary(index)
    var end = resultBoundary(index + 1)
    // The next Text already starts on a new line. Keep intentional blank lines and the final LF.
    if (end < length && this[end - 1] == '\n') {
        end--
        if (this[end - 1] == '\r') end--
    }
    return substring(start, end)
}

@Composable
internal fun ResultText(text: String, limit: Dp, style: TextStyle) {
    val viewport = Modifier.fillMaxWidth().heightIn(max = limit)
    val inset = Modifier.padding(end = 10.dp)
    val ink = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    // Avoid using a large string as a movable group key (hashing it scans the entire result).
    key(remember(text) { Any() }) {
        if (remember(text) { text.needsResultSlices() }) {
            val state = rememberLazyListState()
            SelectionContainer {
                LazyColumn(viewport.resultOverflow(state, ink), state = state) {
                    items(text.resultSliceCount()) { index ->
                        Text(remember(text, index) { text.resultSlice(index) }, inset, style = style)
                    }
                }
            }
        } else {
            val state = rememberScrollState()
            Box(viewport.markdownOverflow(state, ink, vertical = true).verticalScroll(state)) {
                SelectionContainer { Text(text, inset, style = style) }
            }
        }
    }
}

private fun Modifier.resultOverflow(state: LazyListState, ink: Color) = drawWithContent {
    drawContent()
    if (!state.canScrollBackward && !state.canScrollForward) return@drawWithContent
    val layout = state.layoutInfo
    val first = layout.visibleItemsInfo.firstOrNull() ?: return@drawWithContent
    val last = layout.visibleItemsInfo.last()
    val start = first.index + (-first.offset).toFloat() / first.size.coerceAtLeast(1)
    val end = last.index + (size.height - last.offset) / last.size.coerceAtLeast(1)
    val range = layout.totalItemsCount - (end - start)
    if (range <= 0f) return@drawWithContent
    val thumb = (size.height * (end - start) / layout.totalItemsCount).coerceIn(minOf(16.dp.toPx(), size.height), size.height)
    val y = (size.height - thumb) * (start / range).coerceIn(0f, 1f)
    val x = if (layoutDirection == LayoutDirection.Ltr) size.width - 3.dp.toPx() else 3.dp.toPx()
    drawLine(ink, Offset(x, y), Offset(x, y + thumb), 2.dp.toPx())
}
