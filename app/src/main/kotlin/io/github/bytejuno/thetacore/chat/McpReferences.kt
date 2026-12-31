package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.mcp.McpReferenceServer
import io.github.bytejuno.thetacore.mcp.McpReferenceTool

private val nameSpaces = Regex("\\s+")

internal fun explicitMcpQuery(query: String) = query.startsWith("mcp:", ignoreCase = true)

/** Server names and tool names are searchable. Descriptions are for local display only. */
internal suspend fun mcpReferences(query: String,
    directory: suspend () -> List<McpReferenceServer>): List<ReferenceChoice> {
    val servers = directory()
    val term = if (explicitMcpQuery(query)) query.drop(4) else query
    val scoped = '/' in term
    val serverTerm = term.substringBefore('/')
    val toolTerm = term.substringAfter('/')
    val duplicates = servers.groupingBy { it.name.lowercase() }.eachCount()
    return servers.mapNotNull { server ->
        val matches = server.name.contains(serverTerm, true) || server.id.contains(serverTerm, true) ||
            server.name.replace(nameSpaces, "-").contains(serverTerm, true)
        if (scoped && !matches) return@mapNotNull null
        val candidates = if (!scoped && matches) server.tools else server.tools.filter { it.name.contains(toolTerm, true) }
        if (candidates.isEmpty() && (!matches || (scoped && toolTerm.isNotEmpty()))) return@mapNotNull null

        suspend fun stillAvailable(tool: McpReferenceTool?): Boolean {
            val current = directory().singleOrNull { it.id == server.id } ?: return false
            return current.name == server.name && current.revision == server.revision &&
                (tool == null || tool in current.tools)
        }

        val label = if (duplicates[server.name.lowercase()] == 1) server.name else server.name + " · " + server.id
        val excerpt = "MCP server: " + server.name + "\nID: " + server.id
        val tools = candidates.sortedBy { it.name.lowercase() }.map { tool ->
            ReferenceChoice(tool.name, hint = tool.hint, available = { stillAvailable(tool) }) {
                excerpt + "\nTool: " + tool.name + "\nKey: mcp/" + server.id + "/" + tool.name
            }
        }
        ReferenceChoice(label, tools = tools, available = { stillAvailable(null) }) { excerpt }
    }
}
