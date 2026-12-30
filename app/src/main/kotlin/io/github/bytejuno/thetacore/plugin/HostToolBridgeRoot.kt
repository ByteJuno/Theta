package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.execution.Schema202012Validator
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.plugin.tools.HostClockTool
import io.github.bytejuno.thetacore.sdk.Tool
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Process-owned composition. A failed initialization cannot masquerade as a cold restart. */
internal class HostToolBridgeRoot(
    private val budget: PluginExecutionBudget,
    private val hostTool: Tool = HostClockTool(),
) {
    // Startup is one-shot, so reading trusted host metadata must not lose a race against plugin
    // entry listeners that hold shared slots for their lifetime. Tool bodies still use [budget].
    // Allow 4 concurrent metadata slots with 1 per plugin domain so one slow dex plugin cannot
    // starve other plugins or host metadata capture.
    private val metadataBudget = PluginExecutionBudget(processSlots = 4, perPluginSlots = 1, cancellationThreads = 2)
    private val mutex = Mutex()
    private var attempted = false
    private var service: HostToolExecutionService? = null

    /** Open inside the one-shot gate: even a failed open must not retry as a fresh installation. */
    suspend fun initialize(
        screenBackend: io.github.bytejuno.thetacore.plugin.tools.ScreenBackend? = null,
        invocationClock: InvocationClock = budget,
        imageTool: ((InvocationStore) -> Tool)? = null,
        policy: ApprovalPolicy = ApprovalPolicy(),
        skillReader: (suspend (SelectedPluginData, String, String) -> String)? = null,
        rootTool: Tool? = null,
        webTools: List<Tool> = emptyList(),
        screenTools: List<Tool> = emptyList(),
        memoryTools: (InvocationStore) -> List<Tool> = { emptyList() },
        conversationTools: (InvocationStore) -> List<Tool> = { emptyList() },
        learningTool: Tool? = null,
        utilityTools: List<Tool> = emptyList(),
        workspaceTools: List<Tool> = emptyList(),
        terminalTools: List<Tool> = emptyList(),
        browserTools: List<Tool> = emptyList(),
        scriptTools: List<Tool> = emptyList(),
        notificationTool: Tool? = null,
        subagentTool: Tool? = null,
        agentHooks: HostAgentHookRegistry? = null,
        totalTimeoutMillis: () -> Long? = { DEFAULT_TOOL_TOTAL_TIMEOUT_MILLIS },
        activeSkillPackages: (suspend () -> Set<SelectedPluginData>)? = null,
        openStore: () -> InvocationStore,
    ): HostToolExecutionService = withContext(Dispatchers.IO) {
        mutex.withLock {
            service?.let { return@withLock it }
            check(!attempted) { "Bridge initialization already attempted; process restart required" }
            attempted = true
            val store = openStore()
            val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val gate = DefinitionGate()
                val validator = Schema202012Validator()
                val ledger = InvocationLedger(store, gate, validator, policy = policy)
                val recovery = ledger.recoverColdStart(UUID.randomUUID().toString())
                check(recovery !is Mutation.StorageFailure && recovery !is Mutation.Conflict) {
                    "Host tool cold recovery failed: $recovery"
                }
                val catalog = FrozenToolCatalog(gate, metadataBudget, owner, validator, store.runCatalogStore(), approvalPolicy = policy)
                catalog.registerHost("host/clock", "1", hostTool)
                rootTool?.let { catalog.registerHost("host/root_shell", "1", it) }
                webTools.forEach { catalog.registerHost("host/${it.id}", "1", it) }
                screenTools.forEach { catalog.registerHost("host/${it.id}", "1", it) }
                utilityTools.forEach { catalog.registerHost("host/${it.id}", "1", it) }
                workspaceTools.forEach { catalog.registerHost("host/${it.id}", "1", it) }
                terminalTools.forEach { catalog.registerHost("host/${it.id}", "1", it) }
                browserTools.forEach { catalog.registerHost("host/${it.id}", "1", it) }
                scriptTools.forEach { catalog.registerHost("host/${it.id}", "1", it) }
                notificationTool?.let { catalog.registerHost("host/notifications_recent", "1", it) }
                memoryTools(store).forEach { catalog.registerHost("host/${it.id}", "1", it) }
                conversationTools(store).forEach {
                    catalog.registerHost("host/${it.id}", "1", it)
                    if (it is io.github.bytejuno.thetacore.chat.AgentPlanTool) {
                        catalog.registerHost(io.github.bytejuno.thetacore.chat.PLAN_RECALL_KEY, "1",
                            io.github.bytejuno.thetacore.chat.PlanRecallTool(ledger))
                    }
                }
                learningTool?.let { catalog.registerHost(io.github.bytejuno.thetacore.memory.LEARNING_PROPOSE_TOOL_KEY, "1", it) }
                screenBackend?.let {
                    catalog.registerHost("host/screen_info", "1", io.github.bytejuno.thetacore.plugin.tools.HostScreenTool(it))
                }
                catalog.registerHost("host/blob_read", "1", io.github.bytejuno.thetacore.plugin.tools.HostBlobReadTool(ledger))
                catalog.registerHost(
                    io.github.bytejuno.thetacore.agent.execution.CATALOG_SEARCH_TOOL_KEY,
                    "1",
                    io.github.bytejuno.thetacore.plugin.tools.HostToolSearchTool(catalog),
                )
                catalog.registerHost(
                    io.github.bytejuno.thetacore.agent.execution.CATALOG_CALL_TOOL_KEY,
                    "1",
                    io.github.bytejuno.thetacore.plugin.tools.HostToolCallPlaceholderTool(),
                )
                val runSkills = skillReader?.let(::RunSkillReader)
                runSkills?.let { catalog.registerHost("host/skill_read", "1", io.github.bytejuno.thetacore.plugin.tools.HostSkillReadTool(it::read)) }
                if (runSkills != null) {
                    if (activeSkillPackages != null) {
                        catalog.registerHost(INSTALLED_SKILLS, "1", InstalledSkillSearch(runSkills, activeSkillPackages))
                    }
                    catalog.registerHost(SKILL_CATALOG, "1", GitHubSkillCatalogTool(curated = true))
                    catalog.registerHost(SKILL_INSPECT, "1", GitHubSkillCatalogTool(curated = false))
                }
                val images = imageTool?.invoke(store)
                images?.let { catalog.registerHost("host/generate_image", "1", it) }
                subagentTool?.let { catalog.registerHost("host/subagent_run", "1", it) }
                HostToolExecutionService(
                    budget, owner, catalog, ledger, validator,
                    sessionStore = store as? AndroidAgentStore, invocationClock = invocationClock,
                    runSkills = runSkills,
                    runModels = (images as? io.github.bytejuno.thetacore.plugin.tools.HostImageGenerationTool)?.configurations,
                    totalTimeoutMillis = totalTimeoutMillis,
                    agentHooks = agentHooks,
                ).also { service = it }
            } catch (error: Throwable) {
                owner.cancel()
                try { store.close() } catch (close: Throwable) { error.addSuppressed(close) }
                // A metadata timeout is a startup failure. Rethrown as cancellation, every caller
                // awaiting the shared startup would be silently cancelled instead of seeing it.
                if (error is CancellationException && currentCoroutineContext().isActive)
                    throw IllegalStateException("Host tool startup failed", error)
                throw error
            }
        }
    }
}
