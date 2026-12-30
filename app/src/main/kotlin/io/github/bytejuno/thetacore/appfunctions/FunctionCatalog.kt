package io.github.bytejuno.thetacore.appfunctions

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonElement
import java.util.Locale

internal data class FunctionFields(
    val packageName: String,
    val label: String,
    val id: String = "",
    val schema: String = "",
    val category: String = "",
)

internal class FunctionQuery private constructor(private val terms: List<String>) {
    val isEmpty: Boolean get() = terms.isEmpty()

    private val phrase = terms.joinToString(" ")

    fun matches(vararg fields: String): Boolean {
        if (isEmpty) return true
        val normalized = fields.map { it.take(512).lowercase(Locale.ROOT) }
        return terms.all { term -> normalized.any { term in it } }
    }

    private fun rank(fields: FunctionFields): Int? = with(fields) {
        if (!matches(packageName, id, label, schema, category)) return null
        val shortId = id.take(512).substringAfterLast('#')
        when {
            id.equals(phrase, ignoreCase = true) -> 0
            shortId.equals(phrase, ignoreCase = true) -> 1
            packageName.equals(phrase, ignoreCase = true) -> 2
            label.equals(phrase, ignoreCase = true) || schema.equals(phrase, ignoreCase = true) -> 3
            matches(shortId) -> 4
            matches(packageName) || matches(label) -> 5
            else -> 6
        }
    }

    suspend fun <T> page(rows: List<T>, describe: (T) -> FunctionFields): FunctionCatalogPage<T> {
        // Unfiltered browsing needs neither label lookups nor a full scan.
        if (isEmpty) return functionCatalogPage(rows) { true }
        val context = currentCoroutineContext()
        data class Hit<T>(val row: T, val rank: Int, val packageName: String, val id: String)
        val hits = rows.asSequence().take(FUNCTION_CATALOG_SCAN_LIMIT).mapNotNull { row ->
            context.ensureActive()
            val fields = describe(row)
            val rank = rank(fields) ?: return@mapNotNull null
            Hit(row, rank, fields.packageName.take(512), fields.id.take(512))
        }.sortedWith(compareBy<Hit<T>> { it.rank }.thenBy { it.packageName }.thenBy { it.id })
            .take(FUNCTION_CATALOG_LIMIT + 1).toList()
        context.ensureActive()
        return FunctionCatalogPage(hits.take(FUNCTION_CATALOG_LIMIT).map { it.row },
            rows.size > FUNCTION_CATALOG_SCAN_LIMIT || hits.size > FUNCTION_CATALOG_LIMIT)
    }

    companion object {
        fun parse(raw: String): FunctionQuery {
            require(raw.length <= 200 && raw.none { it.isISOControl() || it.category == CharCategory.FORMAT })
            return FunctionQuery(raw.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
                .map { it.lowercase(Locale.ROOT) }.distinct())
        }
    }
}

internal const val FUNCTION_CATALOG_LIMIT = 64
private const val FUNCTION_CATALOG_SCAN_LIMIT = 4096

internal data class FunctionCatalogPage<T>(val entries: List<T>, val truncated: Boolean)

internal fun <T> functionCatalogPage(rows: List<T>, matches: (T) -> Boolean): FunctionCatalogPage<T> {
    val entries = rows.asSequence().take(FUNCTION_CATALOG_SCAN_LIMIT).filter(matches)
        .take(FUNCTION_CATALOG_LIMIT + 1).toList()
    return FunctionCatalogPage(entries.take(FUNCTION_CATALOG_LIMIT),
        rows.size > FUNCTION_CATALOG_SCAN_LIMIT || entries.size > FUNCTION_CATALOG_LIMIT)
}

// Leave room for the enclosing object. Never split an identifier to fit a discovery response.
internal fun FunctionCatalogPage<JsonElement>.fitDiscoveryBudget(): FunctionCatalogPage<JsonElement> {
    var remaining = FUNCTION_REPLY_LIMIT - 128
    val kept = entries.filter { entry ->
        val size = entry.toString().length + 1
        if (size > remaining) false else {
            remaining -= size
            true
        }
    }
    return FunctionCatalogPage(kept, truncated || kept.size < entries.size)
}
