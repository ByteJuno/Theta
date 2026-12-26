package io.github.bytejuno.thetacore.workspace

private const val MAX_LINES = 2_000
private const val MAX_CELLS = 250_000
private const val MAX_ROWS = 160
private const val MAX_COLUMNS = 320

internal data class DiffRow(val old: Int?, val new: Int?, val text: String)
internal data class LineDiff(val added: Int, val removed: Int, val rows: List<DiffRow>, val truncated: Boolean)

// Keep line endings in the comparison. Render CR and missing LF explicitly, including at EOF.
private fun lines(text: String): List<String>? {
    val result = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        if (result.size == MAX_LINES) return null
        val newline = text.indexOf('\n', start)
        val end = if (newline == -1) text.length else newline + 1
        result.add(text.substring(start, end))
        start = end
    }
    return result
}

/** Exact line LCS on the changed middle only. Reject expensive inputs rather than inventing a diff. */
internal fun lineDiff(before: String, after: String): LineDiff? {
    val a = lines(before) ?: return null
    val b = lines(after) ?: return null
    val common = minOf(a.size, b.size)
    var start = 0
    while (start < common && a[start] == b[start]) start++
    var tail = 0
    while (tail < common - start && a[a.lastIndex - tail] == b[b.lastIndex - tail]) tail++
    val m = a.size - start - tail
    val n = b.size - start - tail
    val stride = n + 1
    if ((m + 1) * stride > MAX_CELLS) return null
    val lengths = IntArray((m + 1) * stride)
    for (i in m - 1 downTo 0) for (j in n - 1 downTo 0) {
        val k = i * stride + j
        lengths[k] = if (a[start + i] == b[start + j]) lengths[k + stride + 1] + 1
            else maxOf(lengths[k + stride], lengths[k + 1])
    }
    val rows = mutableListOf<DiffRow>()
    var clipped = false
    fun emit(old: Int?, new: Int?, line: String) {
        val visible = line.removeSuffix("\n").replace('\r', '␍') + if (line.endsWith('\n')) "" else " ⟨EOF⟩"
        val text = if (visible.length <= MAX_COLUMNS) visible else {
            clipped = true
            visible.take(MAX_COLUMNS).dropLastWhile { it.isHighSurrogate() } + "…"
        }
        rows.add(DiffRow(old, new, text))
    }
    var i = 0
    var j = 0
    while (i < m || j < n) {
        if (rows.size == MAX_ROWS) { clipped = true; break }
        val k = i * stride + j
        when {
            i < m && j < n && a[start + i] == b[start + j] -> { i++; j++ }
            i < m && (j == n || lengths[k + stride] >= lengths[k + 1]) -> {
                emit(start + i + 1, null, a[start + i]); i++
            }
            else -> { emit(null, start + j + 1, b[start + j]); j++ }
        }
    }
    return LineDiff(n - lengths[0], m - lengths[0], rows, clipped)
}
