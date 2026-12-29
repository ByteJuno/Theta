package io.github.bytejuno.thetacore.agent.memory

import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln

/** Portable BM25 retrieval. No native tokenizer, SQLite extensions or device locale assumptions. */
object MemoryRanker {
    private fun cjk(cp: Int): Boolean = when (Character.UnicodeScript.of(cp)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
        else -> false
    }

    fun tokenize(text: String): List<String> = buildList { visitTokens(text) { add(it) } }

    private fun visitTokens(text: String, emit: (String) -> Unit) {
        val word = StringBuilder(); var previous: String? = null
        fun flush() { if (word.isNotEmpty()) { emit(word.toString()); word.setLength(0) } }
        text.lowercase(Locale.ROOT).codePoints().forEach { cp ->
            when {
                cjk(cp) -> {
                    flush(); val unit = String(Character.toChars(cp)); emit(unit)
                    previous?.let { emit(it + unit) }; previous = unit
                }
                Character.isDigit(cp) || Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN -> {
                    previous = null; word.appendCodePoint(cp)
                }
                else -> { flush(); previous = null }
            }
        }
        flush()
    }
    fun semanticQuery(query: String) = query.codePoints().anyMatch(::cjk) || tokenize(query).size > 1

    fun rank(entries: List<MemoryEntry>, query: String, nowMs: Long): List<MemoryEntry> {
        val active = entries.filter { it.active(nowMs) }
        if (query.isBlank()) return active.sortedWith(compareByDescending<MemoryEntry> { it.pinned }.thenByDescending { it.updatedAt }.thenBy { it.id })
        val terms = tokenize(query).toSet()
        // Count every token for BM25 length normalization, but retain only query hits.
        // Each document contributes at most once per term to the document frequency.
        val lengths = IntArray(active.size)
        val frequencies = HashMap<String, Int>()
        val documents = active.mapIndexed { index, entry ->
            val hits = HashMap<String, Int>()
            visitTokens(entry.category + " " + entry.content) { token ->
                lengths[index]++
                if (token in terms) {
                    val count = hits[token] ?: 0
                    if (count == 0) frequencies[token] = (frequencies[token] ?: 0) + 1
                    hits[token] = count + 1
                }
            }
            hits
        }
        val average = lengths.average().takeIf { it > 0 } ?: 1.0
        val weights = frequencies.mapValues { (_, df) -> ln(1 + (active.size - df + 0.5) / (df + 0.5)) }
        return active.mapIndexedNotNull { index, entry ->
            val counts = documents[index]
            var lexical = 0.0
            // Preserve query order so floating-point ties resolve as before.
            if (counts.isNotEmpty()) for (term in terms) {
                val count = counts[term] ?: continue
                lexical += weights.getValue(term) * count * 2.2 / (count + 1.2 * (0.25 + 0.75 * lengths[index] / average))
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
