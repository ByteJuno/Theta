package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.mcp.McpReferenceServer
import io.github.bytejuno.thetacore.mcp.McpReferenceTool
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class McpReferencesTest {
    private val tool = McpReferenceTool("list_codes", 2, "Description from server, never in the attachment")
    private val docs = McpReferenceServer("conn1", "My Docs", "revision", listOf(tool,
        McpReferenceTool("find_doc", 3, "hint")))
    private val second = docs.copy(id = "conn2", name = "Other", tools = listOf(tool))

    @Test fun serverAndToolSearchStayScoped() = runBlocking {
        val directory = suspend { listOf(docs, second) }
        assertEquals(listOf("My Docs", "Other"), mcpReferences("LIST_", directory).map { it.label })
        assertEquals(listOf("find_doc", "list_codes"), mcpReferences("mcp:my-docs", directory)
            .single().tools.map { it.label })
        assertEquals("list_codes", mcpReferences("Mcp:CONN2/cODe", directory).single().tools.single().label)
        assertEquals("find_doc", mcpReferences("mcp:/find", directory).single().tools.single().label)
        assertTrue(mcpReferences("other/find", directory).isEmpty())
        val emptyServer = suspend { listOf(docs.copy(tools = emptyList())) }
        assertTrue(mcpReferences("mcp:my-docs/find", emptyServer).isEmpty())
        assertEquals("MCP server: My Docs\nID: conn1", mcpReferences("mcp:", emptyServer).single().load())
    }

    @Test fun sameNameServersPreserveTheirIdentityAndExcludeHintsAndVersions() = runBlocking {
        val results = mcpReferences("") { listOf(docs, second.copy(name = docs.name)) }
        assertEquals(2, results.map { it.label }.distinct().size)
        assertEquals("MCP server: My Docs\nID: conn1", results.first().load())
        val selected = results.last().tools.single()
        assertEquals(tool.hint, selected.hint)
        assertEquals("MCP server: My Docs\nID: conn2\nTool: list_codes\nKey: mcp/conn2/list_codes", selected.load())
    }

    @Test fun revokeRebindAndToolChangesRetireSelections() = runBlocking {
        var current = listOf(docs)
        val server = mcpReferences("list") { current }.single()
        val selected = server.tools.single()
        for (next in listOf(emptyList(), listOf(second), listOf(docs.copy(revision = "new")),
            listOf(docs.copy(name = "renamed")), listOf(docs.copy(tools = listOf(tool.copy(generation = 3)))))) {
            current = next
            assertFalse(checkNotNull(selected.available).invoke())
            assertTrue(runCatching { selected.preview() }.isFailure)
        }
        current = listOf(docs.copy(tools = listOf(tool)))
        assertTrue(checkNotNull(selected.available).invoke())
    }
}
