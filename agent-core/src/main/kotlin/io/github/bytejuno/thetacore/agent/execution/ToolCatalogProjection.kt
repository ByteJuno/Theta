package io.github.bytejuno.thetacore.agent.execution

import io.github.bytejuno.thetacore.agent.ledger.FrozenDefinition
import io.github.bytejuno.thetacore.agent.ledger.Risk
import io.github.bytejuno.thetacore.agent.ledger.Source
import io.github.bytejuno.thetacore.agent.ledger.extractCatalogCallArgs
import io.github.bytejuno.thetacore.agent.protocol.ModelTool
import io.github.bytejuno.thetacore.agent.protocol.modelTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

const val CATALOG_SEARCH_TOOL_KEY = "host/tool_search"
const val CATALOG_CALL_TOOL_KEY = "host/tool_call"

object ToolCatalogLimits {
    const val DIRECT_TOOL_LIMIT = 64
    const val MAX_SNAPSHOT_TOOLS = 4_096
    const val DEFAULT_SEARCH_LIMIT = 10
    const val MAX_SEARCH_LIMIT = 25
    const val MAX_SEARCH_RESPONSE_BYTES = 48 * 1024
    const val MAX_SINGLE_ENTRY_BYTES = 32 * 1024
    const val MAX_DESCRIPTION_BYTES = 1_024
    const val MAX_REPORTED_NAMESPACES = 32
    const val MAX_DESCRIPTION_NAMESPACES = 8
    const val MAX_AMBIGUOUS_CANDIDATES = 8
}

sealed interface CatalogTargetResolution {
    data class Matched(val definition: FrozenDefinition, val unwrappedArgsJson: String) : CatalogTargetResolution
    data class Invalid(val errorJson: String) : CatalogTargetResolution
    data class NotFound(val errorJson: String) : CatalogTargetResolution
    data class Ambiguous(val errorJson: String) : CatalogTargetResolution
}

/**
 * Pure projection layer that keeps first-party `host/` tools directly exposed while switching
 * non-first-party tools (MCP + DEX plugin + script) behind two meta-tools (`tool_search` and
 * `tool_call`) whenever more than [ToolCatalogLimits.DIRECT_TOOL_LIMIT] external tools are active.
 *
 * Total request tool count therefore stays well below OpenAI/Gemini's 128-tool hard cap and keeps
 * prefix KV caches stable across steps.
 */
class CatalogProjection(
    val active: Boolean,
    val exposedTools: List<ModelTool>,
    val hiddenDefinitions: List<FrozenDefinition>,
    val searchModelName: String?,
    val callModelName: String?,
    val ownerDisplayNames: Map<String, String> = emptyMap(),
) {
    private val hiddenByModelName = hiddenDefinitions.associateBy { it.modelName }
    private val hiddenByToolKey = hiddenDefinitions.associateBy { it.toolKey }

    fun displayNamespace(definition: FrozenDefinition): String =
        ownerDisplayNames[definition.owner]?.takeIf { it.isNotBlank() } ?: definition.owner

    private fun rawToolName(definition: FrozenDefinition): String =
        definition.toolKey.substringAfterLast('/')

    fun isHidden(modelName: String): Boolean = active && modelName in hiddenByModelName

    /** Search hidden catalog tools with term ranking, pagination, and strict UTF-8 byte budgets. */
    fun search(
        query: String? = null,
        namespaceOrServer: String? = null,
        limit: Int = ToolCatalogLimits.DEFAULT_SEARCH_LIMIT,
        offset: Int = 0,
        includeSchema: Boolean = true,
    ): String {
        val clampedLimit = limit.coerceIn(1, ToolCatalogLimits.MAX_SEARCH_LIMIT)
        val clampedOffset = offset.coerceAtLeast(0)
        val terms = query.orEmpty()
            .trim()
            .lowercase()
            .split(SEARCH_TERM_SPLIT)
            .filter { it.isNotEmpty() }
        val nsFilter = namespaceOrServer?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val namespaceCounts = hiddenDefinitions
            .groupingBy { displayNamespace(it) }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })

        val filtered = hiddenDefinitions.filter { def ->
            val ns = displayNamespace(def)
            if (nsFilter != null) {
                val nsLower = ns.lowercase()
                val ownerLower = def.owner.lowercase()
                if (nsLower != nsFilter && ownerLower != nsFilter &&
                    !nsLower.contains(nsFilter) && !ownerLower.contains(nsFilter)
                ) return@filter false
            }
            if (terms.isEmpty()) return@filter true
            val haystack = buildString {
                append(ns).append('\n')
                append(def.owner).append('\n')
                append(def.modelName).append('\n')
                append(def.toolKey).append('\n')
                append(rawToolName(def)).append('\n')
                append(def.name).append('\n')
                append(def.description)
            }.lowercase()
            terms.all { haystack.contains(it) }
        }

        val ranked = if (terms.isEmpty()) {
            filtered.sortedWith(compareBy({ displayNamespace(it).lowercase() }, { rawToolName(it).lowercase() }))
        } else {
            val joinedQuery = query!!.trim().lowercase()
            filtered.sortedWith(
                compareBy<FrozenDefinition>(
                    { def ->
                        val raw = rawToolName(def).lowercase()
                        val model = def.modelName.lowercase()
                        val key = def.toolKey.lowercase()
                        when {
                            raw == joinedQuery || model == joinedQuery || key == joinedQuery -> 0
                            terms.all { raw.contains(it) || def.name.lowercase().contains(it) } -> 1
                            else -> 2
                        }
                    },
                    { displayNamespace(it).lowercase() },
                    { rawToolName(it).lowercase() },
                ),
            )
        }

        val page = ranked.drop(clampedOffset).take(clampedLimit)
        val emittedTools = mutableListOf<JsonObject>()
        var usedBytes = 0
        var truncated = false
        for (def in page) {
            val fullEntry = buildEntryJson(def, includeSchema = includeSchema, omitOversizedSchema = false)
            var entryBytes = fullEntry.toString().toByteArray(Charsets.UTF_8).size
            val finalEntry = if (includeSchema && entryBytes > ToolCatalogLimits.MAX_SINGLE_ENTRY_BYTES) {
                buildEntryJson(def, includeSchema = false, omitOversizedSchema = true).also {
                    entryBytes = it.toString().toByteArray(Charsets.UTF_8).size
                }
            } else {
                fullEntry
            }
            if (emittedTools.isNotEmpty() && usedBytes + entryBytes > ToolCatalogLimits.MAX_SEARCH_RESPONSE_BYTES) {
                truncated = true
                break
            }
            emittedTools += finalEntry
            usedBytes += entryBytes
        }

        val returned = emittedTools.size
        val hasMore = clampedOffset + returned < ranked.size
        return buildJsonObject {
            put("ok", true)
            put("total_enabled", hiddenDefinitions.size)
            put("matched", ranked.size)
            put("offset", clampedOffset)
            put("returned", returned)
            put("has_more", hasMore)
            if (hasMore) put("next_offset", clampedOffset + returned)
            if (truncated) put("truncated", true)
            putJsonArray("namespaces") {
                namespaceCounts.take(ToolCatalogLimits.MAX_REPORTED_NAMESPACES).forEach { (name, count) ->
                    add(
                        buildJsonObject {
                            put("name", name)
                            put("tools", count)
                        },
                    )
                }
            }
            putJsonArray("tools") {
                emittedTools.forEach { add(it) }
            }
        }.toString()
    }

    private fun buildEntryJson(
        def: FrozenDefinition,
        includeSchema: Boolean,
        omitOversizedSchema: Boolean,
    ): JsonObject = buildJsonObject {
        put("tool", def.modelName)
        put("namespace", displayNamespace(def))
        put("owner", def.owner)
        put("name", rawToolName(def))
        put("title", def.name)
        put("source", def.source.name)
        val desc = truncateUtf8(def.description.trim(), ToolCatalogLimits.MAX_DESCRIPTION_BYTES)
        if (desc.isNotEmpty()) put("description", desc)
        put("read_only", def.initialRisk == Risk.READ)
        if (omitOversizedSchema) {
            put("schema_omitted", true)
        } else if (includeSchema) {
            val schema = runCatching { Json.parseToJsonElement(def.inputSchema) }.getOrNull()
            if (schema != null) put("input_schema", schema)
        }
    }

    /** Resolve a `tool_call` wrapper invocation onto its real underlying [FrozenDefinition]. */
    fun resolveTarget(rawArgsJson: String): CatalogTargetResolution {
        val root = try {
            Json.parseToJsonElement(rawArgsJson) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return CatalogTargetResolution.Invalid(
            errorJson("INVALID_ARGUMENT", "tool_call arguments must be a JSON object."),
        )

        val rawTool = (root["tool"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return CatalogTargetResolution.Invalid(
                errorJson("INVALID_ARGUMENT", "Missing required non-empty string field 'tool'."),
            )

        val rawNamespace = ((root["namespace"] ?: root["server"]) as? JsonPrimitive)
            ?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        if (rawTool == searchModelName || rawTool == callModelName ||
            rawTool == CATALOG_SEARCH_TOOL_KEY || rawTool == CATALOG_CALL_TOOL_KEY
        ) {
            return CatalogTargetResolution.Invalid(
                errorJson("INVALID_ARGUMENT", "Catalog meta-tools cannot be invoked recursively via tool_call."),
            )
        }

        val unwrappedArgs = extractCatalogCallArgs(rawArgsJson)
            ?: return CatalogTargetResolution.Invalid(
                errorJson("INVALID_ARGUMENT", "Field 'arguments' must be a JSON object when provided."),
            )

        // 1. Exact modelName lookup (always unique).
        hiddenByModelName[rawTool]?.let { return CatalogTargetResolution.Matched(it, unwrappedArgs) }

        // 2. Exact toolKey lookup (always unique).
        hiddenByToolKey[rawTool]?.let { return CatalogTargetResolution.Matched(it, unwrappedArgs) }

        // 3. Exact raw name within optional namespace/server filter.
        val nsMatches = hiddenDefinitions.filter { def ->
            if (rawNamespace == null) true
            else matchesNamespaceExactOrContains(def, rawNamespace)
        }
        val byRawName = nsMatches.filter { rawToolName(it).equals(rawTool, ignoreCase = true) }
        if (byRawName.size == 1) return CatalogTargetResolution.Matched(byRawName.single(), unwrappedArgs)
        if (byRawName.size > 1) return CatalogTargetResolution.Ambiguous(ambiguousJson(rawTool, byRawName))

        // 4. Qualified "<namespace>/<name>" or "<namespace>:<name>" when namespace arg was omitted.
        if (rawNamespace == null) {
            val sepIdx = rawTool.indexOfLast { it == '/' || it == ':' }
            if (sepIdx > 0 && sepIdx < rawTool.lastIndex) {
                val nsPart = rawTool.substring(0, sepIdx).trim()
                val namePart = rawTool.substring(sepIdx + 1).trim()
                val qualified = hiddenDefinitions.filter { def ->
                    rawToolName(def).equals(namePart, ignoreCase = true) &&
                        matchesNamespaceExactOrContains(def, nsPart)
                }
                if (qualified.size == 1) return CatalogTargetResolution.Matched(qualified.single(), unwrappedArgs)
                if (qualified.size > 1) return CatalogTargetResolution.Ambiguous(ambiguousJson(rawTool, qualified))
            }
        }

        return CatalogTargetResolution.NotFound(
            errorJson("UNKNOWN_TOOL", "No enabled catalog tool matched '$rawTool'. Call tool_search to discover valid tool identifiers."),
        )
    }

    private fun matchesNamespaceExactOrContains(def: FrozenDefinition, filter: String): Boolean {
        val f = filter.lowercase()
        val ns = displayNamespace(def).lowercase()
        val owner = def.owner.lowercase()
        return ns == f || owner == f || ns.contains(f) || owner.contains(f)
    }

    private fun ambiguousJson(query: String, candidates: List<FrozenDefinition>): String = buildJsonObject {
        put("ok", false)
        put("code", "AMBIGUOUS_TOOL")
        put("message", "Tool '$query' matched ${candidates.size} enabled catalog tools. Pass the exact 'tool' alias or specify 'namespace'.")
        putJsonArray("candidates") {
            candidates.take(ToolCatalogLimits.MAX_AMBIGUOUS_CANDIDATES).forEach { def ->
                add(
                    buildJsonObject {
                        put("tool", def.modelName)
                        put("namespace", displayNamespace(def))
                        put("owner", def.owner)
                        put("name", rawToolName(def))
                    },
                )
            }
        }
    }.toString()

    private fun errorJson(code: String, message: String): String = buildJsonObject {
        put("ok", false)
        put("code", code)
        put("message", message)
    }.toString()

    companion object {
        private val SEARCH_TERM_SPLIT = Regex("[\\s/_.:-]+")

        fun isCatalogMetaKey(toolKey: String): Boolean =
            toolKey == CATALOG_SEARCH_TOOL_KEY || toolKey == CATALOG_CALL_TOOL_KEY

        fun project(
            definitions: List<FrozenDefinition>,
            ownerDisplayNames: Map<String, String> = emptyMap(),
        ): CatalogProjection {
            val external = definitions.filter { it.source != Source.FIRST_PARTY }
            val searchDef = definitions.firstOrNull { it.toolKey == CATALOG_SEARCH_TOOL_KEY }
            val callDef = definitions.firstOrNull { it.toolKey == CATALOG_CALL_TOOL_KEY }
            val activate = external.size > ToolCatalogLimits.DIRECT_TOOL_LIMIT && searchDef != null && callDef != null
            if (!activate) {
                val direct = definitions
                    .filter { !isCatalogMetaKey(it.toolKey) }
                    .map(::toModelTool)
                return CatalogProjection(
                    active = false,
                    exposedTools = direct,
                    hiddenDefinitions = emptyList(),
                    searchModelName = null,
                    callModelName = null,
                    ownerDisplayNames = ownerDisplayNames,
                )
            }

            val nsSummary = buildNamespaceSummary(external, ownerDisplayNames)
            val searchTool = modelTool(
                name = searchDef.modelName,
                description = "Search ${external.size} enabled plugin, script, and MCP tools by keyword or namespace/server " +
                    "($nsSummary). Returns matching tool aliases, descriptions, and JSON schemas. " +
                    "Pass the chosen 'tool' alias into ${callDef.modelName} to execute it.",
                inputSchema = Json.parseToJsonElement(searchDef.inputSchema) as JsonObject,
            )
            val callTool = modelTool(
                name = callDef.modelName,
                description = "Invoke an enabled plugin, script, or MCP tool discovered via ${searchDef.modelName}. " +
                    "Requires 'tool' (exact alias or unique name) and optional 'arguments' object. " +
                    "All host approvals, permissions, and schema validation apply to the target tool.",
                inputSchema = Json.parseToJsonElement(callDef.inputSchema) as JsonObject,
            )

            val firstPartyTools = definitions
                .filter { it.source == Source.FIRST_PARTY && !isCatalogMetaKey(it.toolKey) }
                .map(::toModelTool)

            return CatalogProjection(
                active = true,
                exposedTools = firstPartyTools + listOf(searchTool, callTool),
                hiddenDefinitions = external.sortedBy { it.modelName },
                searchModelName = searchDef.modelName,
                callModelName = callDef.modelName,
                ownerDisplayNames = ownerDisplayNames,
            )
        }

        private fun toModelTool(def: FrozenDefinition): ModelTool = modelTool(
            def.modelName,
            def.description,
            Json.parseToJsonElement(def.inputSchema) as JsonObject,
        )

        private fun buildNamespaceSummary(
            external: List<FrozenDefinition>,
            ownerDisplayNames: Map<String, String>,
        ): String {
            val counts = external
                .groupingBy { def -> ownerDisplayNames[def.owner]?.takeIf { it.isNotBlank() } ?: def.owner }
                .eachCount()
                .entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
            val preview = counts.take(ToolCatalogLimits.MAX_DESCRIPTION_NAMESPACES).joinToString(", ") { (name, count) ->
                val clean = name.replace('\n', ' ').replace('\r', ' ').trim().take(40)
                "$clean: $count"
            }
            return if (counts.size > ToolCatalogLimits.MAX_DESCRIPTION_NAMESPACES) {
                "$preview, and ${counts.size - ToolCatalogLimits.MAX_DESCRIPTION_NAMESPACES} more"
            } else preview
        }

        fun searchInputSchema(): JsonObject = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("query") { put("type", "string") }
                putJsonObject("namespace") { put("type", "string") }
                putJsonObject("server") { put("type", "string") }
                putJsonObject("limit") {
                    put("type", "integer")
                    put("minimum", 1)
                    put("maximum", ToolCatalogLimits.MAX_SEARCH_LIMIT)
                }
                putJsonObject("offset") {
                    put("type", "integer")
                    put("minimum", 0)
                }
                putJsonObject("include_schema") { put("type", "boolean") }
            }
        }

        fun callInputSchema(): JsonObject = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("tool") { put("type", "string"); put("minLength", 1) }
                putJsonObject("namespace") { put("type", "string") }
                putJsonObject("server") { put("type", "string") }
                putJsonObject("arguments") { put("type", "object") }
            }
            putJsonArray("required") { add(JsonPrimitive("tool")) }
        }

        internal fun truncateUtf8(text: String, maxBytes: Int): String {
            if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
            var low = 0
            var high = text.length
            while (low < high) {
                val mid = (low + high + 1) / 2
                var end = mid
                if (end > 0 && text[end - 1].isHighSurrogate()) end--
                val bytes = text.substring(0, end).toByteArray(Charsets.UTF_8).size
                if (bytes <= maxBytes) low = mid else high = mid - 1
            }
            var safeEnd = low
            if (safeEnd > 0 && text[safeEnd - 1].isHighSurrogate()) safeEnd--
            return text.substring(0, safeEnd) + "…"
        }
    }
}
