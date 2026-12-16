package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.CharacterChat
import io.github.bytejuno.thetacore.agent.ledger.CharacterLore

internal data class LoreHit(val number: Int, val content: String, val trigger: String?, val viaEntry: Boolean,
    val before: Boolean, val included: Boolean, val estimatedTokens: Int)
internal data class LorePreview(val hits: List<LoreHit>, val tokens: Int, val budget: Int, val skippedByChance: List<Int>) {
    fun text(before: Boolean) = hits.filter { it.included && it.before == before }.joinToString("\n\n") { it.content }
}

private fun CharacterLore.matches(text: String, key: String): Boolean {
    if (key.isBlank()) return false
    if (!wholeWords) return text.contains(key, ignoreCase = !caseSensitive)
    fun word(index: Int) = text.getOrNull(index)?.let { it.isLetterOrDigit() || it == '_' } == true
    var start = 0
    while (start <= text.length - key.length) {
        val offset = text.indexOf(key, start, ignoreCase = !caseSensitive)
        if (offset < 0) return false
        if (!word(offset - 1) && !word(offset + key.length)) return true
        start = offset + 1
    }
    return false
}

private fun String.loreCost(): Int {
    var ascii = 0
    var nonAscii = 0
    for (c in this) if (c.code < 128) ascii++ else if (!c.isLowSurrogate()) nonAscii++
    return nonAscii + (ascii + 2) / 3
}

/** Shared by the offline editor and the request builder. Never interpret a card as executable code. */
internal fun CharacterChat.world(
    dialogue: List<String>,
    window: Long?,
    turn: String? = null,
    probabilityPasses: (Int) -> Boolean = { chance -> kotlin.random.Random.nextInt(100) < chance },
): LorePreview {
    val maxTokens = (window ?: 16000L).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    val budget = minOf(card.loreBudget ?: (maxTokens / 4), maxTokens, 6000).coerceAtLeast(0)
    val results = mutableMapOf<Int, LoreHit>()
    val messages = dialogue.takeLast(64).map { it.takeLast(2048) }
    val primary = mutableMapOf<Int, String>()
    val secondary = mutableMapOf<Int, String>()
    val rejected = mutableSetOf<Int>()
    // Index each draw independently so a new match during continuation cannot shift the other results.
    fun passes(index: Int, chance: Int) = when {
        chance == 100 -> true
        chance == 0 -> false
        turn == null -> probabilityPasses(chance)
        else -> kotlin.random.Random((turn.hashCode().toLong() shl 32) or index.toLong()).nextInt(100) < chance
    }
    // Scan each new layer only once. Self-references and cycles terminate because entries fire at most once.
    var layer: List<String>? = null
    do {
        val added = mutableListOf<String>()
        for ((index, entry) in card.lore.withIndex()) {
            if (index in results || index in rejected || entry.text.isBlank()) continue
            val pool = layer ?: messages.takeLast(entry.depth ?: card.loreDepth)
            fun hit(keys: List<String>) = keys.firstOrNull { key -> pool.any { entry.matches(it, key) } }
            if (!entry.always) {
                if (index !in primary) hit(entry.keys)?.let { primary[index] = it }
                if (index !in secondary) hit(entry.secondary)?.let { secondary[index] = it }
                if (index !in primary || entry.secondary.isNotEmpty() && index !in secondary) continue
            }
            val text = expand(entry.text, 18004)
            if (text.isBlank()) continue
            if (!passes(index, entry.probability)) {
                rejected.add(index)
                continue
            }
            val matched = listOfNotNull(primary[index], secondary[index]).joinToString(" + ").ifEmpty { null }
            results[index] = LoreHit(index + 1, text, matched, layer != null, entry.before, false, text.loreCost())
            if (card.recursive) added.add(text)
        }
        layer = added
    } while (added.isNotEmpty() && results.size < card.lore.size)
    val order = compareBy<Int> { card.lore[it].order }.thenBy { it }
    val priority = compareByDescending<Int> { card.lore[it].always }.thenByDescending { card.lore[it].priority }.then(order)
    var used = 0
    val sections = mutableSetOf<Boolean>()
    for (index in results.keys.sortedWith(priority)) {
        val hit = results.getValue(index)
        val cost = hit.estimatedTokens + if (hit.before in sections) 1 else 0
        if (used + cost <= budget) {
            results[index] = hit.copy(included = true)
            used += cost
            sections.add(hit.before)
        }
    }
    val ordered = results.keys.sortedWith(compareByDescending<Int> { card.lore[it].before }.then(order))
    return LorePreview(ordered.map(results::getValue), used, budget, rejected.map { it + 1 }.sorted())
}

private val markers = Regex("\\{\\{([^{}]{1,256})\\}\\}|<(USER|BOT|CHAR)>", RegexOption.IGNORE_CASE)

/** Expand named fields with a finite output and recursion budget. Other markup stays literal. */
internal fun CharacterChat.expand(text: String, limit: Int = 32000): String {
    val out = StringBuilder(minOf(limit, text.length))
    val stack = mutableSetOf<String>()
    var replacements = 0
    fun append(value: String, start: Int = 0, end: Int = value.length) {
        out.append(value, start, minOf(end, start + limit - out.length))
    }
    fun resolve(value: String) {
        var position = 0
        for (match in markers.findAll(value)) {
            if (out.length >= limit || replacements >= 4096) break
            append(value, position, match.range.first)
            position = match.range.last + 1
            val key = (match.groups[1] ?: match.groups[2])!!.value.trim().lowercase()
            if (key.startsWith("//")) continue
            replacements++
            val field = when (key) {
                "char", "bot", "group", "charifnotgroup" -> { append(card.name); continue }
                "user", "notchar" -> { append(userName.ifBlank { "User" }); continue }
                "description" -> card.description
                "personality" -> card.personality
                "scenario" -> card.scenario
                "persona" -> userDescription
                "mesexamples", "mesexamplesraw" -> card.examples
                "charfirstmessage" -> card.greeting
                "charprompt" -> card.instructions
                "newline" -> "\n"
                "noop" -> ""
                else -> null
            }
            if (field == null || stack.size >= 6 || !stack.add(key)) append(match.value)
            else { resolve(field); stack.remove(key) }
        }
        append(value, position)
    }
    resolve(text)
    return out.toString().trimEnd { it.isHighSurrogate() }
}
