package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.subagent.Subtask

// Exclude elapsed time, counters and task state: a progress tick is not a new search.
internal data class TaskSearchText(val prompt: String, val model: String?, val reason: String, val output: String) {
    constructor(row: Subtask) : this(row.receiptPrompt ?: row.prompt, row.model, row.reason, row.output)
}

internal fun List<TaskSearchText>.smallTaskSearch(term: String): Boolean {
    if (term.length > 32) return false
    var budget = 8192L
    for (row in this) {
        budget -= row.prompt.length.toLong() + (row.model?.length ?: 0) + row.reason.length + row.output.length
        if (budget < 0) return false
    }
    return true
}

/** Literal matching without copying or lowercasing the receipt. A repeated prefix in a pasted
 * query must not turn a two-megabyte search into quadratic work. */
internal fun List<TaskSearchText>.taskMatches(term: String, checkActive: () -> Unit = {}): List<Int> {
    if (term.isEmpty()) return indices.toList()
    if (none { maxOf(it.prompt.length, it.model?.length ?: 0, it.reason.length, it.output.length) >= term.length }) {
        return emptyList()
    }
    val fallback = IntArray(term.length)
    fun advance(prefix: Int, c: Char): Int {
        var size = prefix
        while (size > 0 && !term[size].equals(c, ignoreCase = true)) size = fallback[size - 1]
        return if (term[size].equals(c, ignoreCase = true)) size + 1 else 0
    }
    for (i in 1 until term.length) {
        if (i % 4096 == 0) checkActive()
        fallback[i] = advance(fallback[i - 1], term[i])
    }
    fun matches(text: String): Boolean {
        if (text.length < term.length) return false
        var prefix = 0
        for (i in text.indices) {
            if (i % 4096 == 0) checkActive()
            prefix = advance(prefix, text[i])
            if (prefix == term.length) return true
        }
        return false
    }
    return indices.filter { index ->
        val row = this[index]
        matches(row.prompt) || matches(row.model.orEmpty()) || matches(row.reason) || matches(row.output)
    }
}
