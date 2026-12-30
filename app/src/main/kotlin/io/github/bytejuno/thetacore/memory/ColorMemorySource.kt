package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.ledger.Source
import io.github.bytejuno.thetacore.plugin.FrozenToolCatalog
import io.github.bytejuno.thetacore.plugin.PluginInvocation
import io.github.bytejuno.thetacore.plugin.PluginInvocationResult
import io.github.bytejuno.thetacore.plugin.PluginInvocationStatus
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolRisk
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal const val COLOR_MEMORY_PLUGIN = "io.github.bytejuno.theta.plugin.coloros"
private const val TOOL = "coloros_memory_search"
private const val KEY = "$COLOR_MEMORY_PLUGIN/$TOOL"
private const val ACTION = "brief_summaries"

internal fun FrozenToolCatalog.Entry.supportsBriefSummaries(): Boolean {
    if (definition.source != Source.THIRD_PARTY || definition.owner != COLOR_MEMORY_PLUGIN ||
        definition.toolKey != KEY || (definition.version.toLongOrNull() ?: 0) < 14 ||
        spec.risk != ToolRisk.READ || !spec.idempotent || !spec.parallelSafe) return false
    val fields = spec.inputSchema["properties"] as? JsonObject ?: return false
    val action = fields["action"] as? JsonObject ?: return false
    return (action["enum"] as? JsonArray)?.contains(JsonPrimitive(ACTION)) == true
}

/** No tool text, IDs, fallback queries or arbitrary object fields enter the briefing. */
internal fun colorMemorySignals(outcome: PluginInvocationResult, now: Long): List<BriefSignal> {
    val result = outcome.result ?: return emptyList()
    if (outcome.status != PluginInvocationStatus.SUCCEEDED || result.isError || result.effect != ToolEffect.NONE)
        return emptyList()
    val data = result.structured as? JsonObject ?: return emptyList()
    val rows = data["summaries"] as? JsonArray ?: return emptyList()
    if (data.keys != setOf("ok", "count", "summaries") || data["ok"] != JsonPrimitive(true) ||
        rows.size !in 1..5 || data["count"] != JsonPrimitive(rows.size)) return emptyList()
    return rows.mapNotNull { item ->
        val text = (item as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
        if (text.length !in 1..160 || text.isBlank() || text.any { it.isISOControl() } ||
            !Charsets.UTF_8.newEncoder().canEncode(text)) return@mapNotNull null
        BriefSignal(BriefSource.COLOROS, now, text.trim())
    }.distinct()
}

/** Pin the registration for the whole check, including model dispatch and commit. */
internal class ColorMemorySource(private val host: ThetaApplication, private val catalog: FrozenToolCatalog) {
    private val entry = catalog.registeredEntry(KEY)?.takeIf { it.supportsBriefSummaries() }

    fun available(): Boolean = entry != null && RootRuntime.rootReady &&
        !host.plugins.isSafeMode && host.plugins.capabilities.isToolEnabled(COLOR_MEMORY_PLUGIN, TOOL) &&
        catalog.registeredEntry(KEY) === entry && entry.failureWindow?.isQuarantined(entry.tool) != true

    suspend fun read(now: Long): List<BriefSignal> {
        val binding = entry ?: return emptyList()
        if (!available()) return emptyList()
        val caller = currentCoroutineContext().job
        var pending: PluginInvocation? = null
        try {
            // Keep the invocation handle even if cancellation races manager admission.
            withContext(NonCancellable) {
                caller.ensureActive()
                pending = host.plugins.invokeTool(COLOR_MEMORY_PLUGIN, binding.tool,
                    buildJsonObject { put("action", ACTION) }) {
                    val policy = host.briefings.read().policy
                    caller.isActive && policy.enabled && BriefSource.COLOROS in policy.sources && available()
                }
            }
            val outcome = requireNotNull(pending).terminal.await()
            return if (available()) colorMemorySignals(outcome, now) else emptyList()
        } finally {
            pending?.cancel()
        }
    }
}
