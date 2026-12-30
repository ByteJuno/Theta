package io.github.bytejuno.thetacore.provider

internal const val PROVIDER_MODEL_LIMIT = 256

/** Rank exact names before normalized fragments, then abbreviations. Never use a display key as an ID. */
internal class ModelLookup(query: String) {
    private val raw = query.trim().lowercase()
    private val words = delimiters.split(raw).filter(String::isNotEmpty).distinct()

    fun rank(id: String, alias: String? = null, provider: String? = null): Int? {
        if (raw.isEmpty()) return 0
        if (raw == id.lowercase() || raw == alias?.lowercase()) return 0
        val fields = listOfNotNull(id, alias, provider)
        if (fields.any { it.contains(raw, ignoreCase = true) }) return 1
        if (words.isEmpty()) return null
        val compact = fields.map { it.lowercase().filter(Char::isLetterOrDigit) }
        var score = 2
        for (word in words) {
            if (compact.any { word in it }) continue
            // Avoid matching version numbers and short suffixes across unrelated digits.
            if (word.length < 3 || word.none(Char::isLetter)) return null
            if (compact.none { field ->
                    var from = 0
                    word.all { c ->
                        val index = field.indexOf(c, from)
                        from = index + 1
                        index >= 0
                    }
                }) return null
            score = 3
        }
        return score
    }

    private companion object {
        val delimiters = Regex("[^\\p{L}\\p{N}]+")
    }
}

internal fun <T> List<T>.modelResults(query: String, rank: ModelLookup.(T) -> Int?): List<T> {
    if (query.isBlank()) return this
    val lookup = ModelLookup(query)
    return mapNotNull { model -> lookup.rank(model)?.let { it to model } }
        .sortedBy { it.first }.map { it.second }
}

internal fun List<ConfiguredProvider>.providerResults(query: String): List<ConfiguredProvider> = modelResults(query) { p ->
    val name = p.connection.displayName
    rank(name) ?: p.models.minOfOrNull { rank(it.modelId, it.alias, name) ?: Int.MAX_VALUE }?.takeIf { it < Int.MAX_VALUE }
}

/** Keep the response order for imports even when the search order is different. */
internal class RemoteCandidates(
    ids: List<String>, val added: Set<String>, private val names: Map<String, String?> = emptyMap(),
) {
    val models = ids.filter { it.isNotBlank() && it.length <= 256 }.distinct()
    val capacity = (PROVIDER_MODEL_LIMIT - added.size).coerceAtLeast(0)
    private val nonChat = models.filterTo(mutableSetOf(), ::isLikelyNonChatModelId)

    fun results(query: String, hideAdded: Boolean, hideNonChat: Boolean): List<String> =
        models.filter { (!hideAdded || it !in added) && (!hideNonChat || it !in nonChat) }
            .modelResults(query) { rank(it, names[it]) }

    fun chosen(selection: Set<String>): List<String> = models.filter { it in selection && it !in added }
}
