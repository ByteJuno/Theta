package io.github.bytejuno.thetacore.plugin.tools

import io.github.bytejuno.thetacore.agent.execution.CATALOG_CALL_TOOL_KEY
import io.github.bytejuno.thetacore.agent.execution.CATALOG_SEARCH_TOOL_KEY
import io.github.bytejuno.thetacore.agent.execution.CatalogProjection
import io.github.bytejuno.thetacore.agent.execution.ToolCatalogLimits
import io.github.bytejuno.thetacore.plugin.FrozenToolCatalog
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * First-party catalog discovery tool invoked automatically when more than
 * [ToolCatalogLimits.DIRECT_TOOL_LIMIT] non-first-party tools are enabled for a run.
 */
internal class HostToolSearchTool(private val catalog: FrozenToolCatalog) : Tool {
    override val id = CATALOG_SEARCH_TOOL_KEY.removePrefix("host/")
    override val spec = ToolSpec(
        name = "tool_search",
        description = "Search enabled plugin, script, and MCP tools by keyword or namespace/server and return their schemas.",
        inputSchema = CatalogProjection.searchInputSchema(),
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 15_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val definitions = catalog.frozen(env.runId)?.values?.toList()
            ?: return ToolResult(
                text = "No frozen tool catalog is active for this run.",
                isError = true,
                effect = ToolEffect.NONE,
            )
        val projection = CatalogProjection.project(definitions, catalog.ownerDisplayNames(env.runId))
        if (!projection.active) {
            return ToolResult(
                text = "Catalog search mode is not active for this run; tools are already directly exposed.",
                isError = true,
                effect = ToolEffect.NONE,
            )
        }
        val query = args["query"]?.jsonPrimitive?.contentOrNull
        val ns = (args["namespace"] ?: args["server"])?.jsonPrimitive?.contentOrNull
        val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: ToolCatalogLimits.DEFAULT_SEARCH_LIMIT
        val offset = args["offset"]?.jsonPrimitive?.intOrNull ?: 0
        val includeSchema = args["include_schema"]?.jsonPrimitive?.booleanOrNull ?: true
        val json = projection.search(
            query = query,
            namespaceOrServer = ns,
            limit = limit,
            offset = offset,
            includeSchema = includeSchema,
        )
        return ToolResult(text = json, effect = ToolEffect.NONE)
    }
}

/**
 * Schema descriptor for `host/tool_call`. Actual calls are unwrapped inside `LedgerToolExecutor`
 * and `InvocationLedger` onto the real target `FrozenDefinition` so permissions, schemas, leases,
 * and recovery never bypass host governance.
 */
internal class HostToolCallPlaceholderTool : Tool {
    override val id = CATALOG_CALL_TOOL_KEY.removePrefix("host/")
    override val spec = ToolSpec(
        name = "tool_call",
        description = "Invoke an enabled plugin, script, or MCP tool discovered via tool_search.",
        inputSchema = CatalogProjection.callInputSchema(),
        risk = ToolRisk.READ,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 15_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = ToolResult(
        text = "Direct invocation of tool_call is unsupported; it must be unwrapped by the ledger executor.",
        isError = true,
        effect = ToolEffect.NONE,
    )
}
