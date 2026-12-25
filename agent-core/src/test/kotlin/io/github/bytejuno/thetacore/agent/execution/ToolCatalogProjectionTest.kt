package io.github.bytejuno.thetacore.agent.execution

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ToolCatalogProjectionTest {

    private fun hostDef(key: String, risk: Risk = Risk.READ) = FrozenDefinition(
        toolKey = key,
        modelName = key.replace('/', '_'),
        name = key.substringAfterLast('/'),
        description = "Built-in $key",
        inputSchema = """{"type":"object","properties":{}}""",
        declaredRisk = risk,
        source = Source.FIRST_PARTY,
        owner = "host",
        version = "1",
        generation = 1,
        parallelSafe = true,
        exclusiveResource = null,
        idempotent = true,
        outputSchema = null,
    )

    private fun mcpDef(
        connId: String,
        rawName: String,
        desc: String = "Tool $rawName",
        schema: String = """{"type":"object","properties":{"q":{"type":"string"}},"required":["q"]}""",
        risk: Risk = Risk.WRITE,
    ): FrozenDefinition {
        val key = "mcp/$connId/$rawName"
        return FrozenDefinition(
            toolKey = key,
            modelName = ModelToolNames.allocate(listOf(key)).getValue(key),
            name = rawName,
            description = desc,
            inputSchema = schema,
            declaredRisk = risk,
            source = Source.MCP,
            owner = "mcp/$connId",
            version = "1",
            generation = 1,
            parallelSafe = false,
            exclusiveResource = null,
            idempotent = false,
            outputSchema = null,
        )
    }

    private fun metaDefs() = listOf(
        FrozenDefinition(
            CATALOG_SEARCH_TOOL_KEY, "host_tool_search", "tool_search", "search",
            CatalogProjection.searchInputSchema().toString(), Risk.READ, Source.FIRST_PARTY,
            "host", "1", 1, true, null, true, null,
        ),
        FrozenDefinition(
            CATALOG_CALL_TOOL_KEY, "host_tool_call", "tool_call", "call",
            CatalogProjection.callInputSchema().toString(), Risk.READ, Source.FIRST_PARTY,
            "host", "1", 1, false, null, false, null,
        ),
    )

    @Test
    fun directModeBelowOrAt64ExposesToolsDirectlyAndHidesMetaTools() {
        val defs = listOf(hostDef("host/clock")) + metaDefs() + (1..64).map { mcpDef("srv1", "t$it") }
        val projection = CatalogProjection.project(defs, mapOf("mcp/srv1" to "GitHub"))
        assertFalse(projection.active)
        assertEquals(65, projection.exposedTools.size)
        assertTrue(projection.exposedTools.none { it.name == "host_tool_search" || it.name == "host_tool_call" })
        assertTrue(projection.hiddenDefinitions.isEmpty())
    }

    @Test
    fun catalogModeAbove64ReplacesExternalToolsWithMetaToolsAndSupportsSearchPaginationAndBudgets() {
        val hugeSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("payload") {
                    put("type", "string")
                    put("description", "x".repeat(35_000))
                }
            }
        }.toString()
        val externals = (1..70).map { idx ->
            when (idx) {
                1 -> mcpDef("srv1", "search_issues", desc = "Search GitHub issues by query")
                2 -> mcpDef("srv2", "search_issues", desc = "Search Linear issues")
                3 -> mcpDef("srv3", "huge_tool", desc = "Oversized schema tool", schema = hugeSchema)
                else -> mcpDef("srv1", "op_$idx", desc = "Operation $idx " + "d".repeat(500))
            }
        }
        val names = ModelToolNames.allocate(externals.map { it.toolKey } + listOf("host/clock", CATALOG_SEARCH_TOOL_KEY, CATALOG_CALL_TOOL_KEY))
        val defs = (listOf(hostDef("host/clock")) + metaDefs() + externals).map { it.copy(modelName = names.getValue(it.toolKey)) }
        val owners = mapOf("mcp/srv1" to "GitHub", "mcp/srv2" to "Linear", "mcp/srv3" to "Docs")

        val projection = CatalogProjection.project(defs, owners)
        assertTrue(projection.active)
        assertEquals(3, projection.exposedTools.size) // host/clock + tool_search + tool_call
        assertEquals(70, projection.hiddenDefinitions.size)

        // Exact query ranking + namespace filter
        val searchJson = Json.parseToJsonElement(
            projection.search(query = "search_issues", namespaceOrServer = "GitHub"),
        ).jsonObject
        assertEquals(true, searchJson["ok"]?.jsonPrimitive?.boolean)
        assertEquals(1, searchJson["matched"]?.jsonPrimitive?.int)
        assertEquals("GitHub", searchJson["tools"]?.jsonArray?.get(0)?.jsonObject?.get("namespace")?.jsonPrimitive?.content)

        // Oversized single entry omits schema
        val hugeJson = Json.parseToJsonElement(projection.search(query = "huge_tool")).jsonObject
        val hugeEntry = hugeJson["tools"]!!.jsonArray[0].jsonObject
        assertEquals(true, hugeEntry["schema_omitted"]?.jsonPrimitive?.boolean)
        assertNull(hugeEntry["input_schema"])

        // Pagination
        val page1 = Json.parseToJsonElement(projection.search(limit = 5, offset = 0)).jsonObject
        assertEquals(5, page1["returned"]?.jsonPrimitive?.int)
        assertEquals(true, page1["has_more"]?.jsonPrimitive?.boolean)
        assertEquals(5, page1["next_offset"]?.jsonPrimitive?.int)

        // Collision disambiguation
        val ambiguous = projection.resolveTarget("""{"tool":"search_issues","arguments":{"q":"bug"}}""")
        assertTrue(ambiguous is CatalogTargetResolution.Ambiguous)
        val ambObj = Json.parseToJsonElement((ambiguous as CatalogTargetResolution.Ambiguous).errorJson).jsonObject
        assertEquals("AMBIGUOUS_TOOL", ambObj["code"]?.jsonPrimitive?.content)
        assertEquals(2, ambObj["candidates"]?.jsonArray?.size)

        // Disambiguated by namespace or qualified form
        val byNs = projection.resolveTarget("""{"tool":"search_issues","namespace":"Linear","arguments":{"q":"bug"}}""")
        assertTrue(byNs is CatalogTargetResolution.Matched)
        assertEquals("mcp/srv2/search_issues", (byNs as CatalogTargetResolution.Matched).definition.toolKey)

        val byQualified = projection.resolveTarget("""{"tool":"GitHub/search_issues","arguments":{"q":"bug"}}""")
        assertTrue(byQualified is CatalogTargetResolution.Matched)
        assertEquals("mcp/srv1/search_issues", (byQualified as CatalogTargetResolution.Matched).definition.toolKey)

        // Recursive call rejected
        val recursive = projection.resolveTarget("""{"tool":"${projection.searchModelName}"}""")
        assertTrue(recursive is CatalogTargetResolution.Invalid)

        // Unknown tool rejected
        val missing = projection.resolveTarget("""{"tool":"does_not_exist"}""")
        assertTrue(missing is CatalogTargetResolution.NotFound)
    }

    @Test
    fun ledgerUnwrappingPreservesApprovalPolicySchemaValidationAndRejectsHiddenDirectCall() {
        val gate = DefinitionGate()
        val validator = Schema202012Validator()
        val deniedKey = "mcp/srv1/dangerous"
        val askKey = "mcp/srv1/write_op"
        val policy = ApprovalPolicy(
            denied = { it.definition?.toolKey == deniedKey },
            askTools = { setOf(askKey) },
        )
        val store = TestStore()
        val ledger = InvocationLedger(store, gate, validator, policy = policy)
        ledger.recoverColdStart("epoch-1")

        val externals = (1..65).map { idx ->
            when (idx) {
                1 -> mcpDef("srv1", "dangerous", risk = Risk.WRITE)
                2 -> mcpDef("srv1", "write_op", risk = Risk.WRITE)
                else -> mcpDef("srv1", "op_$idx", risk = Risk.WRITE)
            }
        }
        val allKeys = externals.map { it.toolKey } + listOf("host/clock", CATALOG_SEARCH_TOOL_KEY, CATALOG_CALL_TOOL_KEY)
        val names = ModelToolNames.allocate(allKeys)
        val defs = (listOf(hostDef("host/clock")) + metaDefs() + externals).map { it.copy(modelName = names.getValue(it.toolKey)) }
        defs.forEach(gate::install)

        val bridge = object : ToolExecutionBridge {
            override fun submit(ticket: ExecutionTicket) = Unit
            override suspend fun awaitTerminal(callId: String) = Unit
            override fun requestCancel(callId: String) = Unit
        }
        val executor = LedgerToolExecutor(ledger, gate, defs, bridge, ownerDisplayNames = mapOf("mcp/srv1" to "Srv1"))
        val identity = RunIdentity("chain-1", "sess-1", "run-1")
        executor.freeze(identity)

        val callMeta = executor.projection.callModelName!!
        val hiddenDirect = defs.first { it.toolKey == askKey }.modelName
        fun makeCall(idx: Int, name: String, argsJson: String) = object : CollectedCall {
            override val binding: CallBinding = BindingValue("p", "req-1", "resp-1", idx, "w$idx", UUID.randomUUID().toString())
            override val name: String = name
            override val argsJson: String = argsJson
            override val complete: Boolean = true
            override val emptyArguments: Boolean = argsJson.isBlank() || argsJson == "{}"
        }

        val cDenied = makeCall(0, callMeta, """{"tool":"dangerous","arguments":{"q":"x"}}""")
        val cBadSchema = makeCall(1, callMeta, """{"tool":"op_3","arguments":{}}""")
        val cAsk = makeCall(2, callMeta, """{"tool":"write_op","arguments":{"q":"ok"}}""")
        val cDirectHidden = makeCall(3, hiddenDirect, """{"q":"bypass"}""")

        executor.register(identity, "step-1", listOf(cDenied, cBadSchema, cAsk, cDirectHidden), cancelled = false)

        // 1. Denied target is rejected by ApprovalPolicy on the REAL target toolKey
        val mDenied = ledger.validateAndPrepare(cDenied.binding.callId)
        assertTrue(mDenied is Mutation.Applied)
        val rDenied = (mDenied as Mutation.Applied).record
        assertEquals(Status.REJECTED, rDenied.state)
        assertEquals(deniedKey, rDenied.input.definition?.toolKey)
        assertEquals(callMeta, rDenied.input.catalogMetaTool)

        // 2. Invalid inner arguments fail Schema202012Validator on target inputSchema
        val mBad = ledger.validateAndPrepare(cBadSchema.binding.callId)
        assertTrue("Expected Applied, got $mBad", mBad is Mutation.Applied)
        val rBad = (mBad as Mutation.Applied).record
        assertEquals(Status.REJECTED, rBad.state)
        assertEquals("Invalid arguments", rBad.result?.text)

        // 3. Ask target waits for approval bound to REAL target toolKey (NOT host/tool_call!)
        val mAsk = ledger.validateAndPrepare(cAsk.binding.callId)
        assertTrue("Expected Applied, got $mAsk", mAsk is Mutation.Applied)
        val rAsk = (mAsk as Mutation.Applied).record
        assertEquals(Status.WAITING_APPROVAL, rAsk.state)
        assertEquals(askKey, rAsk.input.definition?.toolKey)
        assertEquals("""{"q":"ok"}""", rAsk.executionArgs)
        rAsk.validate()

        // Approving ALLOW_ALWAYS binds permanent grant strictly to the REAL target toolKey.
        val mGrant = ledger.decideApproval(cAsk.binding.callId, rAsk.pending!!.id, Decision.ALLOW_ALWAYS)
        assertTrue(mGrant is Mutation.Applied)
        val grants = ledger.permanentGrants()
        assertEquals(1, grants.size)
        assertEquals(askKey, grants.single().definition.toolKey)

        // 4. Direct call to hidden tool bypassing tool_call is rejected
        val rHidden = ledger.get(cDirectHidden.binding.callId)!!
        assertTrue(rHidden.input.toolAdmissionRejected)
        assertEquals(Status.REJECTED, rHidden.state)
    }
}
