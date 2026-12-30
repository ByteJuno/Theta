package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.agent.execution.Schema202012Validator
import io.github.bytejuno.thetacore.agent.ledger.DefinitionGate
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class ColorMemorySourceTest {
    private fun result(rows: JsonArray, count: Int = rows.size, extra: Boolean = false) = PluginInvocationResult(
        PluginInvocationStatus.SUCCEEDED, ToolResult("raw result must never be included", buildJsonObject {
            put("ok", true)
            put("count", count)
            put("summaries", rows)
            if (extra) put("body", "unexpected")
        }, effect = ToolEffect.NONE))

    @Test fun onlyBoundedPlainSummariesAreAccepted() {
        val text = "中".repeat(158) + "😊"
        val rows = buildJsonArray {
            add(text); add(text); add("a".repeat(161)); add("two\nlines"); addJsonObject { put("id", 4) }
        }
        assertEquals(listOf(BriefSignal(BriefSource.COLOROS, 52, text)), colorMemorySignals(result(rows), 52))
        assertTrue(colorMemorySignals(result(buildJsonArray { add(1); add(JsonNull); add("  ") }), 52).isEmpty())
    }

    @Test fun rejectUnrecognizedEnvelopesCountsAndFailureResults() {
        val rows = buildJsonArray { add("preview") }
        val success = result(rows)
        for (response in listOf(result(rows, extra = true), result(rows, 2),
            result(buildJsonArray { repeat(6) { add("extra") } }),
            success.copy(status = PluginInvocationStatus.TIMED_OUT),
            success.copy(result = success.result!!.copy(isError = true)),
            success.copy(result = success.result!!.copy(effect = ToolEffect.APPLIED)),
            success.copy(result = ToolResult("text only")))) {
            assertTrue(colorMemorySignals(response, 1).isEmpty())
        }
    }

    @Test fun requiresCurrentReadOnlyRegistrationWithSummaryAction() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val budget = PluginExecutionBudget(2, 2)
        try {
            val catalog = FrozenToolCatalog(DefinitionGate(), budget, owner, Schema202012Validator())
            val tool = object : Tool {
                override val id = "coloros_memory_search"
                override val spec = ToolSpec(id, "Search", buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("action") {
                            put("type", "string")
                            putJsonArray("enum") { add("brief_summaries") }
                        }
                    }
                }, idempotent = true, parallelSafe = true)
                override suspend fun call(args: JsonObject, env: ToolEnv) = error("no discovery calls")
            }
            val key = catalog.registerPlugin(COLOR_MEMORY_PLUGIN, "14", tool).toolKey
            val entry = requireNotNull(catalog.registeredEntry(key))
            assertTrue(entry.supportsBriefSummaries())
            assertFalse(entry.copy(definition = entry.definition.copy(version = "13")).supportsBriefSummaries())
            assertFalse(entry.copy(definition = entry.definition.copy(owner = "other")).supportsBriefSummaries())
            assertFalse(entry.copy(spec = entry.spec.copy(risk = ToolRisk.WRITE)).supportsBriefSummaries())
            assertFalse(entry.copy(spec = entry.spec.copy(inputSchema = buildJsonObject {})).supportsBriefSummaries())
            catalog.revokePluginTool(COLOR_MEMORY_PLUGIN, tool.id)
            assertNull(catalog.registeredEntry(key))
            catalog.registerPlugin(COLOR_MEMORY_PLUGIN, "14", tool)
            assertNotSame(entry, catalog.registeredEntry(key))
        } finally {
            budget.close()
            owner.cancel()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class ColorMemoryAdmissionTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun workerChecksPermissionBeforePluginEntryAndDisallowsInteractiveApproval() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val budget = PluginExecutionBudget(2, 2)
        val context = HostPluginContext(COLOR_MEMORY_PLUGIN, RuntimeEnvironment.getApplication(), dir.root,
            owner, budget, PluginSettingsStorage(dir.root, androidPluginSettingsCipher(COLOR_MEMORY_PLUGIN)),
            onFault = {})
        var calls = 0
        val tool = object : Tool {
            override val id = "coloros_memory_search"
            override val spec = ToolSpec(id, "Search", buildJsonObject {}, idempotent = true, parallelSafe = true)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                calls++
                check(env.unattended)
                check(!env.requestApproval("Unexpected", ToolRisk.WRITE))
                return ToolResult(structured = buildJsonObject {
                    put("ok", true); put("count", 1); putJsonArray("summaries") { add("Trip") }
                }, effect = ToolEffect.NONE)
            }
        }
        try {
            context.register(tool)
            context.activateExtensions()
            val args = buildJsonObject { put("action", "brief_summaries") }
            val blocked = context.startTool(tool, args) { false }
            assertEquals(PluginInvocationStatus.REJECTED, blocked.terminal.await().status)
            blocked.actualExited.await()
            assertEquals(0, calls)
            val admitted = context.startTool(tool, args) { true }
            assertEquals(listOf(BriefSignal(BriefSource.COLOROS, 100, "Trip")),
                colorMemorySignals(admitted.terminal.await(), 100))
            admitted.actualExited.await()
            assertEquals(1, calls)
        } finally {
            context.beginClose().forEach { it() }
            context.scope.cancel()
            budget.close()
            owner.cancel()
        }
    }
}
