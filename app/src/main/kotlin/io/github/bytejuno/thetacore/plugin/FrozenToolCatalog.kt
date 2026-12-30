package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.execution.CATALOG_CALL_TOOL_KEY
import io.github.bytejuno.thetacore.agent.execution.CATALOG_SEARCH_TOOL_KEY
import io.github.bytejuno.thetacore.agent.execution.CatalogProjection
import io.github.bytejuno.thetacore.agent.execution.ModelToolNames
import io.github.bytejuno.thetacore.agent.execution.Schema202012Validator
import io.github.bytejuno.thetacore.agent.execution.ToolCatalogLimits
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.automation.TASK_PROGRESS_KEY
import io.github.bytejuno.thetacore.automation.TASK_REPORT_KEY
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal class MetadataCaptureTimeoutException(
    val actualExited: Deferred<Unit>,
    cause: TimeoutCancellationException,
) : IllegalStateException("Tool metadata capture timed out", cause)

internal class MetadataCapacityUnavailableException(
    val nextRelease: Deferred<Unit>,
) : IllegalStateException("Metadata capacity unavailable; registration remains pending")

/** Scoped host registry, not the asynchronously published plugin UI list. Registration, revocation,
 * freeze and dispatch share the ledger's definition gate. Only trusted host code holds this object.
 */
internal class FrozenToolCatalog(
    val gate: DefinitionGate,
    private val budget: PluginExecutionBudget,
    private val owner: CoroutineScope,
    private val validator: Schema202012Validator,
    private val store: RunCatalogStore? = null,
    private val metadataCaptureTimeoutMs: Long = 5_000L,
    private val approvalPolicy: ApprovalPolicy = ApprovalPolicy(),
) {
    init {
        require(metadataCaptureTimeoutMs in 1L..5_000L) {
            "Metadata capture timeout must be in 1..5000 ms"
        }
    }

    internal data class Entry(
        val definition: FrozenDefinition,
        val tool: Tool,
        val spec: ToolSpec,
        val failureWindow: PluginToolFailureWindow? = null,
    )
    private val entries = mutableMapOf<String, Entry>()
    private val runs = mutableMapOf<String, Map<String, FrozenDefinition>>()
    private val runOwnerDisplayNames = mutableMapOf<String, Map<String, String>>()
    private val generations = mutableMapOf<String, Long>()
    private val pluginEpochs = mutableMapOf<String, Long>()
    private class SubagentOwner(val pluginId: String, val registration: Any)
    private val subagentOwners = mutableMapOf<String, SubagentOwner>()
    private val pluginFailureWindows = mutableMapOf<String, PluginToolFailureWindow>()
    /** Installed by the process execution owner; runs under the definition gate. */
    var onMcpRevoked: (String) -> Unit = {}

    /** Trusted MCP metadata is already detached; publish the entire refresh in one scheduling gate. */
    fun replaceMcp(connection: String, version: String, tools: List<io.github.bytejuno.thetacore.mcp.McpTool>) = gate.withGate {
        require(io.github.bytejuno.thetacore.agent.mcp.validMcpName(connection))
        val specs = tools.map { it to detachSpec(it.spec).also(::validateSpec) }
        val prefix = "mcp/$connection/"
        val keys = specs.map { prefix + it.first.id }.toSet()
        entries.keys.filter { it.startsWith(prefix) && it !in keys }.toList().forEach(::revoke)
        specs.forEach { (tool, spec) ->
            val key = prefix + tool.id
            val previous = entries[key]?.definition
            val candidate = buildDefinition(key, spec, Source.MCP, "mcp/$connection", version,
                previous?.generation ?: ((generations[key] ?: 0) + 1))
            val definition = if (previous == candidate) previous else candidate.copy(
                generation = (generations[key] ?: 0) + 1)
            generations[key] = definition.generation
            entries[key] = Entry(definition, tool, spec)
            gate.install(definition)
        }
    }
    fun beginMcpRefresh(connection: String) = gate.withGate {
        mcpKeys(connection).forEach(gate::beginRefresh)
    }
    fun mcpKeys(connection: String): Set<String> = gate.withGate {
        entries.keys.filterTo(linkedSetOf()) { it.startsWith("mcp/$connection/") }
    }
    fun revokeMcp(connection: String) = gate.withGate {
        gate.clearFreshness("mcp/$connection")
        mcpKeys(connection).forEach(::revoke)
        onMcpRevoked(connection)
    }

    /** Atomically replaces all script tools under `script/<namespace>/` without restarting the host. */
    fun replaceScripts(namespace: String, version: String, tools: List<Pair<String, Tool>>) = gate.withGate {
        require(namespace.isNotBlank() && '/' !in namespace) { "Invalid script namespace: $namespace" }
        val specs = tools.map { (toolName, tool) ->
            Triple(toolName, tool, detachSpec(tool.spec).also(::validateSpec))
        }
        val prefix = "script/$namespace/"
        val keys = specs.map { prefix + it.first }.toSet()
        entries.keys.filter { it.startsWith(prefix) && it !in keys }.toList().forEach(::revoke)
        specs.forEach { (toolName, tool, spec) ->
            val key = prefix + toolName
            val previous = entries[key]?.definition
            val candidate = buildDefinition(
                key, spec, Source.THIRD_PARTY, "script/$namespace", version,
                previous?.generation ?: ((generations[key] ?: 0) + 1),
            )
            val definition = if (previous == candidate) previous else candidate.copy(
                generation = (generations[key] ?: 0) + 1,
            )
            generations[key] = definition.generation
            entries[key] = Entry(definition, tool, spec)
            gate.install(definition)
        }
    }

    fun revokeScripts(namespace: String) = gate.withGate {
        val prefix = "script/$namespace/"
        entries.keys.filter { it.startsWith(prefix) }.toList().forEach(::revoke)
    }

    fun revokeAllScripts() = gate.withGate {
        entries.keys.filter { it.startsWith("script/") }.toList().forEach(::revoke)
    }

    /**
     * Smoothly refreshes script tools for an active run at a complete tool-step boundary while
     * preserving existing modelName allocations for all non-script and unchanged tools.
     */
    fun refreshRunScripts(runId: String): List<FrozenDefinition>? = gate.withGate {
        val current = runs[runId] ?: return@withGate null
        val nonScriptDefs = current.values.filter { !it.toolKey.startsWith("script/") }
        val existingScriptByKey = current.values
            .filter { it.toolKey.startsWith("script/") }
            .associateBy { it.toolKey }
        val liveScripts = entries.filterKeys { it.startsWith("script/") }

        val existingKeys = existingScriptByKey.keys
        val liveKeys = liveScripts.keys
        val unchanged = existingKeys == liveKeys && liveScripts.all { (k, entry) ->
            val prev = existingScriptByKey[k]
            prev != null && prev.generation == entry.definition.generation
        }
        if (unchanged) return@withGate null

        val usedModelNames = nonScriptDefs.mapTo(linkedSetOf()) { it.modelName }
        val updatedScriptDefs = liveScripts.entries.sortedBy { it.key }.map { (key, entry) ->
            val existingName = existingScriptByKey[key]?.modelName?.takeIf { it !in usedModelNames }
            val allocated = existingName ?: allocateUniqueScriptModelName(key, usedModelNames)
            usedModelNames += allocated
            approvalPolicy.freezeRisk(entry.definition.copy(modelName = allocated))
        }
        val combined = (nonScriptDefs + updatedScriptDefs).sortedBy { it.modelName }
        val snapshot = combined.associateBy { it.modelName }
        gate.updateRunScripts(runId, combined)
        runs[runId] = snapshot
        combined
    }

    private fun allocateUniqueScriptModelName(toolKey: String, used: Set<String>): String {
        val base = ModelToolNames.allocate(listOf(toolKey)).getValue(toolKey)
        if (base !in used) return base
        var suffix = 2
        while ("${base}_$suffix" in used) suffix++
        return "${base}_$suffix"
    }

    fun isBudgetClosed(): Boolean = budget.isClosed() || !owner.isActive

    private fun resolvePluginFailureWindow(
        pluginId: String,
        supplied: PluginToolFailureWindow?,
    ): PluginToolFailureWindow = supplied ?: gate.withGate {
        pluginFailureWindows.getOrPut(pluginId) { PluginToolFailureWindow() }
    }

    suspend fun registerHost(key: String, version: String, tool: Tool): FrozenDefinition {
        require(key.startsWith("host/") && key.length > 5)
        return requireNotNull(
            registerKnownKey(
                key = key,
                budgetDomain = key,
                source = Source.FIRST_PARTY,
                ownerId = "host",
                version = version,
                tool = tool,
                pluginEpoch = null,
                failureWindow = null,
                commit = { it() },
            ),
        )
    }

    suspend fun registerSubagent(
        templateId: String,
        ownerId: String,
        version: String,
        tool: Tool,
        registration: Any = tool,
        begin: (reserve: () -> Long) -> Long? = { it() },
        commit: (install: () -> FrozenDefinition) -> FrozenDefinition? = { it() },
    ): FrozenDefinition? {
        require(validSubagentTemplateId(templateId)) { "Invalid subagent template id" }
        validateVersion(version)
        val key = "subagent/$templateId"
        try {
            return registerKnownKey(
                key = key, budgetDomain = ownerId, source = Source.THIRD_PARTY,
                ownerId = ownerId, version = version, tool = tool, pluginEpoch = null,
                failureWindow = null, commit = commit,
                begin = { reserve -> begin { gate.withGate {
                    val current = subagentOwners[key]
                    require(current == null || (current.pluginId == ownerId && current.registration === registration)) {
                        "Subagent template id already registered: $templateId"
                    }
                    subagentOwners[key] = SubagentOwner(ownerId, registration)
                    reserve()
                } } },
            ).also { if (it == null) revokeSubagent(templateId, ownerId, registration) }
        } catch (error: Throwable) {
            revokeSubagent(templateId, ownerId, registration)
            throw error
        }
    }

    fun ownsSubagent(templateId: String, ownerId: String, registration: Any): Boolean = gate.withGate {
        val key = "subagent/$templateId"
        val current = subagentOwners[key]
        current?.pluginId == ownerId && current.registration === registration && key in entries
    }

    fun revokeSubagent(templateId: String, ownerId: String, registration: Any) {
        if (!validSubagentTemplateId(templateId)) return
        gate.withGate {
            val key = "subagent/$templateId"
            val current = subagentOwners[key]
            if (current?.pluginId == ownerId && current.registration === registration) revoke(key)
        }
    }

    suspend fun registerPlugin(
        pluginId: String,
        version: String,
        tool: Tool,
        toolId: String? = null,
        failureWindow: PluginToolFailureWindow? = null,
    ): FrozenDefinition {
        validatePluginOwner(pluginId)
        validateVersion(version)
        val resolvedFailureWindow = resolvePluginFailureWindow(pluginId, failureWindow)
        if (toolId != null) {
            validatePluginToolId(toolId)
            val key = "$pluginId/$toolId"
            require(!key.startsWith("host/") && !key.startsWith("mcp/")) { "Reserved tool prefix" }
            val epoch = gate.withGate { pluginEpochs[pluginId] ?: 0L }
            return requireNotNull(
                registerKnownKey(
                    key = key,
                    budgetDomain = pluginId,
                    source = Source.THIRD_PARTY,
                    ownerId = pluginId,
                    version = version,
                    tool = tool,
                    pluginEpoch = epoch,
                    failureWindow = resolvedFailureWindow,
                    commit = { it() },
                ),
            )
        }
        val epoch = gate.withGate { pluginEpochs[pluginId] ?: 0L }
        val captured = CompletableDeferred<Pair<String, ToolSpec>>()
        if (isBudgetClosed()) throw IllegalStateException("Metadata budget closed")
        val nextRelease = budget.nextSlotRelease()
        val lease = budget.submit(
            pluginId,
            owner,
            onCancel = { captured.cancel() },
            onExit = {},
        ) {
            try {
                val id = tool.id.toString()
                val detached = detachSpec(tool.spec)
                captured.complete(id to detached)
            } catch (_: Throwable) {
                captured.completeExceptionally(IllegalArgumentException("Tool metadata failed"))
            }
        } ?: if (isBudgetClosed()) {
            throw IllegalStateException("Metadata budget closed")
        } else {
            throw MetadataCapacityUnavailableException(nextRelease)
        }
        val (resolvedId, spec) = try {
            withTimeout(metadataCaptureTimeoutMs) {
                captured.await().also { lease.actualExited.await() }
            }
        } catch (timeout: TimeoutCancellationException) {
            lease.cancel()
            if (currentCoroutineContext().isActive) {
                throw MetadataCaptureTimeoutException(lease.actualExited, timeout)
            }
            throw timeout
        } catch (error: Throwable) {
            lease.cancel()
            if (error is CancellationException && currentCoroutineContext().isActive) {
                throw IllegalStateException("Tool metadata capture cancelled", error)
            }
            throw error
        }
        validatePluginToolId(resolvedId)
        validateSpec(spec)
        val key = "$pluginId/$resolvedId"
        require(!key.startsWith("host/") && !key.startsWith("mcp/")) { "Reserved tool prefix" }
        return gate.withGate {
            check((pluginEpochs[pluginId] ?: 0L) == epoch) { "Plugin revoked during metadata capture" }
            val generation = (generations[key] ?: 0) + 1
            generations[key] = generation
            val definition = buildDefinition(
                key = key,
                spec = spec,
                source = Source.THIRD_PARTY,
                ownerId = pluginId,
                version = version,
                generation = generation,
            )
            entries[key] = Entry(definition, tool, spec, resolvedFailureWindow)
            gate.install(definition)
            definition
        }
    }

    /**
     * Registers a plugin tool while executing [commit] as the single atomic publish boundary
     * around [gate] installation. Returning `null` from [commit] aborts publication cleanly
     * without ever installing the entry into [entries] or [gate].
     */
    internal suspend fun registerPluginAtomically(
        pluginId: String,
        version: String,
        tool: Tool,
        toolId: String,
        failureWindow: PluginToolFailureWindow? = null,
        commit: (install: () -> FrozenDefinition) -> FrozenDefinition?,
    ): FrozenDefinition? {
        validatePluginOwner(pluginId)
        validateVersion(version)
        validatePluginToolId(toolId)
        val key = "$pluginId/$toolId"
        require(!key.startsWith("host/") && !key.startsWith("mcp/")) { "Reserved tool prefix" }
        val resolvedFailureWindow = resolvePluginFailureWindow(pluginId, failureWindow)
        val epoch = gate.withGate { pluginEpochs[pluginId] ?: 0L }
        return registerKnownKey(
            key = key,
            budgetDomain = pluginId,
            source = Source.THIRD_PARTY,
            ownerId = pluginId,
            version = version,
            tool = tool,
            pluginEpoch = epoch,
            failureWindow = resolvedFailureWindow,
            commit = commit,
        )
    }

    private suspend fun registerKnownKey(
        key: String,
        budgetDomain: String,
        source: Source,
        ownerId: String,
        version: String,
        tool: Tool,
        pluginEpoch: Long?,
        failureWindow: PluginToolFailureWindow?,
        commit: (install: () -> FrozenDefinition) -> FrozenDefinition?,
        begin: (reserve: () -> Long) -> Long? = { it() },
    ): FrozenDefinition? {
        val generation = begin { gate.withGate {
            if (pluginEpoch != null) {
                check((pluginEpochs[ownerId] ?: 0L) == pluginEpoch) { "Plugin revoked before metadata capture" }
            }
            val next = (generations[key] ?: 0) + 1
            generations[key] = next
            gate.beginRefresh(key)
            next
        } } ?: return null
        try {
            val captured = CompletableDeferred<ToolSpec>()
            if (isBudgetClosed()) throw IllegalStateException("Metadata budget closed")
            val nextRelease = budget.nextSlotRelease()
            val lease = budget.submit(
                budgetDomain,
                owner,
                onCancel = { captured.cancel() },
                onExit = {},
            ) {
                try {
                    captured.complete(detachSpec(tool.spec))
                } catch (_: Throwable) {
                    captured.completeExceptionally(IllegalArgumentException("Tool metadata failed"))
                }
            } ?: if (isBudgetClosed()) {
                throw IllegalStateException("Metadata budget closed")
            } else {
                throw MetadataCapacityUnavailableException(nextRelease)
            }
            val spec = try {
                withTimeout(metadataCaptureTimeoutMs) { captured.await().also { lease.actualExited.await() } }
            } catch (timeout: TimeoutCancellationException) {
                lease.cancel()
                if (currentCoroutineContext().isActive) {
                    throw MetadataCaptureTimeoutException(lease.actualExited, timeout)
                }
                throw timeout
            } catch (error: Throwable) {
                lease.cancel()
                if (error is CancellationException && currentCoroutineContext().isActive) {
                    throw IllegalStateException("Tool metadata capture cancelled", error)
                }
                throw error
            }
            validateSpec(spec)
            val definition = buildDefinition(
                key = key,
                spec = spec,
                source = source,
                ownerId = ownerId,
                version = version,
                generation = generation,
            )
            val published = commit {
                gate.withGate {
                    check(generations[key] == generation) { "Registration revoked/replaced during metadata capture" }
                    if (pluginEpoch != null) {
                        check((pluginEpochs[ownerId] ?: 0L) == pluginEpoch) { "Plugin revoked during metadata capture" }
                    }
                    entries[key] = Entry(definition, tool, spec, failureWindow)
                    gate.install(definition)
                    definition
                }
            }
            if (published == null) {
                gate.withGate {
                    if (generations[key] == generation) {
                        entries.remove(key)
                        gate.uninstall(key)
                    }
                }
            }
            return published
        } catch (error: Throwable) {
            gate.withGate {
                if (generations[key] == generation) {
                    entries.remove(key)
                    gate.uninstall(key)
                }
            }
            throw error
        }
    }

    private fun detachSpec(raw: ToolSpec): ToolSpec = raw.copy(
        name = raw.name.toString(),
        description = raw.description.toString(),
        inputSchema = Json.parseToJsonElement(raw.inputSchema.toString()).jsonObject,
        outputSchema = raw.outputSchema?.let { Json.parseToJsonElement(it.toString()).jsonObject },
        exclusiveResource = raw.exclusiveResource?.toString(),
    )

    private fun validateSpec(spec: ToolSpec) {
        require(spec.name.isNotBlank()) { "Tool name must not be blank" }
        require(validator.supported(spec.inputSchema.toString())) { "Unsupported input schema" }
        require(spec.outputSchema == null || validator.supported(spec.outputSchema.toString())) { "Unsupported output schema" }
        require(spec.timeoutMs == null || spec.timeoutMs in 1L..MAX_TOOL_TIMEOUT_MILLIS) { "Tool timeout out of bounds" }
        require(spec.exclusiveResource == null || (spec.exclusiveResource!!.isNotBlank() && spec.exclusiveResource!!.length <= 256)) {
            "Invalid exclusiveResource"
        }
    }

    private fun buildDefinition(
        key: String,
        spec: ToolSpec,
        source: Source,
        ownerId: String,
        version: String,
        generation: Long,
    ): FrozenDefinition =
        // This standalone alias is provisional; freeze assigns names against the whole directory.
        FrozenDefinition(
            key,
            ModelToolNames.allocate(listOf(key)).getValue(key),
            spec.name,
            spec.description,
            spec.inputSchema.toString(),
            Risk.valueOf(spec.risk.name),
            source,
            ownerId,
            version,
            generation,
            spec.parallelSafe,
            spec.exclusiveResource,
            spec.idempotent,
            spec.outputSchema?.toString(),
            spec.timeoutMs,
        )

    fun revoke(key: String) = gate.withGate {
        subagentOwners.remove(key)
        generations[key] = (generations[key] ?: 0) + 1
        entries.remove(key)
        gate.uninstall(key)
    }

    fun revokePluginTool(pluginId: String, toolId: String) {
        validatePluginOwner(pluginId)
        validatePluginToolId(toolId)
        revoke("$pluginId/$toolId")
    }

    fun revokePlugin(pluginId: String) = gate.withGate {
        if (!validPluginId(pluginId)) return@withGate
        pluginEpochs[pluginId] = (pluginEpochs[pluginId] ?: 0L) + 1
        val prefix = "$pluginId/"
        val matchingKeys = (entries.keys + generations.keys + subagentOwners.keys)
            .filter { key ->
                key.startsWith(prefix) ||
                    subagentOwners[key]?.pluginId == pluginId ||
                    entries[key]?.definition?.let { it.source == Source.THIRD_PARTY && it.owner == pluginId } == true
            }
            .distinct()
        matchingKeys.forEach { key ->
            subagentOwners.remove(key)
            generations[key] = (generations[key] ?: 0) + 1
            entries.remove(key)
            gate.uninstall(key)
        }
    }

    fun pluginToolKeys(pluginId: String): Set<String> = gate.withGate {
        entries.values
            .filter { it.definition.source == Source.THIRD_PARTY && it.definition.owner == pluginId }
            .mapTo(linkedSetOf()) { it.definition.toolKey }
    }
    fun freeze(runId: String): Map<String, FrozenDefinition> = freezeSubset(runId, null)

    fun bindOwnerDisplayNames(runId: String, names: Map<String, String>) = gate.withGate {
        if (names.isEmpty()) runOwnerDisplayNames.remove(runId)
        else runOwnerDisplayNames[runId] = LinkedHashMap(names)
    }

    fun ownerDisplayNames(runId: String): Map<String, String> = gate.withGate {
        runOwnerDisplayNames[runId].orEmpty()
    }

    fun freezeSubset(runId: String, allowedToolKeys: Set<String>?, scheduledTools: Set<String> = emptySet()): Map<String, FrozenDefinition> = gate.withGate {
        gate.checkFreshness()
        runs[runId]?.let { return@withGate LinkedHashMap(it) }
        // Existing persisted runs MUST reuse their original frozen mapping across restarts,
        // never re-allocate aliases against the current tool directory.
        store?.loadRunCatalog(runId)?.let { persisted ->
            return@withGate restoreLocked(runId, persisted)
        }
        val baseSelected = entries.filterKeys { key ->
            (!key.isScheduledOnly() || key in scheduledTools) &&
                !CatalogProjection.isCatalogMetaKey(key) &&
                (allowedToolKeys == null || key in allowedToolKeys)
        }
        val firstParty = baseSelected.filterValues { it.definition.source == Source.FIRST_PARTY }
        val rawExternal = baseSelected.filterValues { it.definition.source != Source.FIRST_PARTY }
        val external = if (rawExternal.size > ToolCatalogLimits.MAX_SNAPSHOT_TOOLS) {
            android.util.Log.w(
                "ThetaCatalog",
                "Run $runId external tool count ${rawExternal.size} exceeded cap ${ToolCatalogLimits.MAX_SNAPSHOT_TOOLS}; truncating.",
            )
            rawExternal.entries.sortedBy { it.key }.take(ToolCatalogLimits.MAX_SNAPSHOT_TOOLS)
                .associateTo(linkedMapOf()) { it.key to it.value }
        } else {
            rawExternal
        }
        val selected = LinkedHashMap<String, Entry>(firstParty.size + external.size + 2).apply {
            putAll(firstParty)
            putAll(external)
            if (external.size > ToolCatalogLimits.DIRECT_TOOL_LIMIT) {
                this@FrozenToolCatalog.entries[CATALOG_SEARCH_TOOL_KEY]?.let { put(CATALOG_SEARCH_TOOL_KEY, it) }
                this@FrozenToolCatalog.entries[CATALOG_CALL_TOOL_KEY]?.let { put(CATALOG_CALL_TOOL_KEY, it) }
            }
        }
        val names = ModelToolNames.allocate(selected.keys)
        val snapshot = selected.values.map { entry ->
            approvalPolicy.freezeRisk(entry.definition.copy(modelName = names.getValue(entry.definition.toolKey)))
        }.sortedBy { it.modelName }.associateBy { it.modelName }
        check(snapshot.size == selected.size) { "Model tool names must be unique" }
        store?.saveRunCatalog(runId, snapshot.values.toList())
        gate.freezeRun(runId, snapshot.values)
        runs[runId] = snapshot
        LinkedHashMap(snapshot)
    }

    /** Restore a persisted run catalog from durable storage without re-allocating model names. */
    fun restore(runId: String): Map<String, FrozenDefinition>? = gate.withGate {
        runs[runId]?.let { return@withGate LinkedHashMap(it) }
        val persisted = store?.loadRunCatalog(runId) ?: return@withGate null
        restoreLocked(runId, persisted)
    }

    /** Restore an explicitly provided persisted run catalog into both this catalog and [gate]. */
    fun restore(runId: String, definitions: Collection<FrozenDefinition>): Map<String, FrozenDefinition> = gate.withGate {
        val canonical = definitions.sortedBy { it.modelName }.associateBy { it.modelName }
        require(canonical.size == definitions.size) { "Model tool names must be unique" }
        require(definitions.map { it.toolKey }.distinct().size == definitions.size) { "Tool keys must be unique" }
        store?.loadRunCatalog(runId)?.let { persisted ->
            require(persisted.associateBy { it.modelName } == canonical) {
                "Restored catalog conflicts with persisted run catalog for $runId"
            }
        }
        restoreLocked(runId, canonical.values)
    }

    /** Restore every persisted run catalog into both this catalog and [gate]. */
    fun restoreAll(): Map<String, Map<String, FrozenDefinition>> = gate.withGate {
        val persisted = store?.loadAllRunCatalogs().orEmpty()
        linkedMapOf<String, Map<String, FrozenDefinition>>().apply {
            persisted.forEach { (runId, definitions) ->
                put(runId, restoreLocked(runId, definitions))
            }
        }
    }

    private fun restoreLocked(runId: String, definitions: Collection<FrozenDefinition>): Map<String, FrozenDefinition> {
        val restored = gate.restoreRun(runId, definitions)
        val existing = runs[runId]
        require(existing == null || existing == restored) { "Run directory is immutable" }
        runs[runId] = restored
        return LinkedHashMap(restored)
    }

    /** Recover a pending step: prefer the full persisted run catalog when available, and fall back
     * to persisted call definitions only for pre-v6 runs that have no saved run catalog. */
    fun restorePending(runId: String, definitions: List<FrozenDefinition>) = gate.withGate {
        val full = runs[runId] ?: store?.loadRunCatalog(runId)?.let { restoreLocked(runId, it) }
        if (full != null) {
            for (definition in definitions) {
                require(full[definition.modelName] == definition) {
                    "Pending definition conflicts with persisted run catalog for $runId"
                }
            }
            return@withGate
        }
        restoreLocked(runId, definitions)
        Unit
    }
    fun definition(runId: String, name: String): FrozenDefinition? = gate.withGate { runs[runId]?.get(name) }
    private fun String.isScheduledOnly() = this == TASK_PROGRESS_KEY || this == TASK_REPORT_KEY
    fun registeredDefinitions(includeScheduled: Boolean = false): List<FrozenDefinition> = gate.withGate {
        entries.values.mapNotNull { entry -> entry.definition.takeIf { includeScheduled || !it.toolKey.isScheduledOnly() } }
    }
    fun registeredEntry(key: String): Entry? = gate.withGate { entries[key] }
    fun toolForKey(key: String): Tool? = registeredEntry(key)?.tool
    /** Null means this run has no frozen catalog here, which says nothing about whether a name is unknown. */
    fun frozen(runId: String): Map<String, FrozenDefinition>? = gate.withGate { runs[runId]?.let { LinkedHashMap(it) } }
    val frozenRunCount: Int get() = gate.withGate { runs.size }
    fun release(runId: String) = gate.withGate {
        runs.remove(runId)
        runOwnerDisplayNames.remove(runId)
        gate.releaseRun(runId)
    }
    fun current(definition: FrozenDefinition): Entry? = gate.withGate {
        entries[definition.toolKey]
    }
}
