package io.github.bytejuno.thetacore.subagent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val HANDOFF_LIMIT = 4096

/** Limit the JSON actually inserted into the child prompt, including keys and escaping.
 * Never send more of any original output than the previous per-task cap allowed. */
internal fun handoffData(outputs: List<Pair<Int, String>>): JsonObject {
    require(outputs.size in 1..63)
    val limit = HANDOFF_LIMIT / outputs.size
    val excerpts = outputs.associate { (number, text) ->
        val excerpt = if (text.length <= limit) text else
            text.take(limit - 1).dropLastWhile { it.isHighSurrogate() } + "…"
        number.toString() to JsonPrimitive(excerpt)
    }
    val data = JsonObject(excerpts)
    val excess = data.toString().length - HANDOFF_LIMIT
    if (excess <= 0) return data

    // Protect short answers first. Split the remaining encoded space equally among long
    // answers without changing dependency order or ever cutting serialized JSON in half.
    val lengths = excerpts.values.map { it.toString().length }.sorted()
    var remaining = lengths.sum() - excess
    var share = remaining / lengths.size
    for ((index, length) in lengths.withIndex()) {
        share = remaining / (lengths.size - index)
        if (length > share) break
        remaining -= length
    }
    return JsonObject(excerpts.mapValues { (_, value) -> value.fitEncoded(share) })
}

private fun JsonPrimitive.fitEncoded(limit: Int): JsonPrimitive {
    if (toString().length <= limit) return this
    val text = content
    fun prefix(count: Int) = JsonPrimitive(text.substring(0, text.offsetByCodePoints(0, count)) + "…")
    var low = 0
    var high = text.codePointCount(0, text.length) - 1
    while (low < high) {
        val mid = (low + high + 1) / 2
        if (prefix(mid).toString().length <= limit) low = mid else high = mid - 1
    }
    return prefix(low)
}
