package io.github.bytejuno.thetacore.appfunctions

import java.util.Locale

internal class FunctionQuery private constructor(private val terms: List<String>) {
    val isEmpty: Boolean get() = terms.isEmpty()

    fun matches(vararg fields: String): Boolean {
        if (isEmpty) return true
        val normalized = fields.map { it.take(512).lowercase(Locale.ROOT) }
        return terms.all { term -> normalized.any { term in it } }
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
