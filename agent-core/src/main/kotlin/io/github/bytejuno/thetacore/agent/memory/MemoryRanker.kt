package io.github.bytejuno.thetacore.agent.memory

import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln

/** Portable BM25 retrieval. No native tokenizer, SQLite extensions or device locale assumptions. */
object MemoryRanker {
    private fun cjk(cp: Int): Boolean = Character.UnicodeScript.of(cp) in setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.HANGUL)

    fun tokenize(text: String): List<String> {
        val result = mutableListOf<String>(); val word = StringBuilder(); var previous: String? = null
        fun flush() { if (word.isNotEmpty()) { result += word.toString(); word.setLength(0) } }
        text.lowercase(Locale.ROOT).codePoints().forEach { cp ->
            when {
                cjk(cp) -> {
                    flush(); val unit = String(Character.toChars(cp)); result += unit
                    previous?.let { result += it + unit }; previous = unit
                }
                Character.isDigit(cp) || Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN -> {
                    previous = null; word.appendCodePoint(cp)
                }
                else -> { flush(); previous = null }
            }
        }
        flush(); return result
    }
    fun semanticQuery(query: String) = query.codePoints().anyMatch(::cjk) || tokenize(query).size > 1

    fun rank(entries: List<MemoryEntry>, query: String, nowMs: Long): List<MemoryEntry> {
        val active = entries.filter { it.active(nowMs) }
        if (query.isBlank()) return active.sortedWith(compareByDescending<MemoryEntry> { it.pinned }.thenByDescending { it.updatedAt }.thenBy { it.id })
        val terms = tokenize(query).toSet()
        val documents = active.map { tokenize(it.category + " " + it.content) }
        val average = documents.map { it.size }.average().takeIf { it > 0 } ?: 1.0
        val frequencies = terms.associateWith { term -> documents.count { term in it } }
        return active.mapIndexedNotNull { index, entry ->
            val tokens = documents[index]; val counts = tokens.groupingBy { it }.eachCount()
            var lexical = 0.0
            for (term in terms) {
                val count = counts[term] ?: continue
                val df = frequencies.getValue(term)
                val idf = ln(1 + (active.size - df + 0.5) / (df + 0.5))
                lexical += idf * count * 2.2 / (count + 1.2 * (0.25 + 0.75 * tokens.size / average))
            }
            val literal = entry.content.contains(query, true) || entry.category.contains(query, true)
            if (lexical == 0.0 && !literal) return@mapIndexedNotNull null
            val age = (nowMs.toDouble() - entry.updatedAt).coerceAtLeast(0.0)
            val recency = exp(-ln(2.0) * age / (30.0 * 86_400_000))
            val score = lexical + (if (literal) 1.0 else 0.0) + (if (entry.pinned) 1.5 else 0.0) +
                0.25 * entry.importance.coerceIn(1, 5) + 0.5 * recency + 0.15 * ln(1.0 + entry.accessCount.coerceAtLeast(0))
            entry to score
        }.sortedWith(compareByDescending<Pair<MemoryEntry, Double>> { it.second }.thenByDescending { it.first.updatedAt }.thenBy { it.first.id }).map { it.first }
    }
}
