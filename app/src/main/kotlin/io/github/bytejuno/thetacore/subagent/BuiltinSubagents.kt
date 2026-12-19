package io.github.bytejuno.thetacore.subagent

import io.github.bytejuno.thetacore.agent.run.ToolCallAncestry
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.reasoningChoices
import io.github.bytejuno.thetacore.sdk.SubagentRunResult
import io.github.bytejuno.thetacore.sdk.SubagentTaskRequest
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.sdk.subagentRunResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val BUILTIN_SUBAGENT_KEY = "host/subagent_run"

internal data class SubagentActivity(val running: Int = 0, val waiting: Int = 0)

/** One admission queue for all foreground and scheduled calls to the built-in delegation tool. */
internal class BuiltinSubagents(
    initial: SubagentPreferences,
    private val persist: (SubagentPreferences) -> Unit,
    private val catalog: suspend (String) -> ProviderCatalog,
) {
    private val settings = MutableStateFlow(initial)
    val preferences = settings.asStateFlow()
    private val counts = MutableStateFlow(SubagentActivity())
    val activity = counts.asStateFlow()
    private val monitor = SubagentMonitor()
    fun observe(session: String, callId: String) = monitor.observe(session, callId)
    private val saving = Mutex()
    private val admission = Mutex()
    private val policyLock = Any()
    private val parents = mutableSetOf<String>()

    suspend fun save(next: SubagentPreferences) = saving.withLock {
        withContext(NonCancellable + Dispatchers.IO) {
            persist(next)
            synchronized(policyLock) { settings.value = next }
        }
    }

    /** Admit in FIFO order. A running job keeps its slot until its cancellation handlers finish. */
    private suspend fun withSlot(block: suspend () -> SubagentRunResult): SubagentRunResult {
        var admitted = false
        counts.update { it.copy(waiting = it.waiting + 1) }
        try {
            admission.withLock {
                while (!admitted) {
                    combine(settings, counts) { policy, state -> !policy.enabled || state.running < policy.parallel }
                        .first { it }
                    currentCoroutineContext().ensureActive()
                    // The cap may change between the flow wakeup and admission.
                    synchronized(policyLock) {
                        val policy = settings.value
                        if (!policy.enabled) return subagentRunResult("", "", SubagentStatus.CANCELLED, "",
                            reason = "Built-in subagents disabled before start")
                        if (counts.value.running < policy.parallel) {
                            counts.update { it.copy(waiting = it.waiting - 1, running = it.running + 1) }
                            admitted = true
                        }
                    }
                }
            }
            return block()
        } finally {
            counts.update { if (admitted) it.copy(running = it.running - 1) else it.copy(waiting = it.waiting - 1) }
        }
    }

    suspend fun run(callId: String, session: String, tasks: List<SubagentTaskRequest>,
        execute: suspend TaskProgress.(SubagentTaskRequest) -> SubagentRunResult): List<SubagentRunResult> {
        return runResumable(callId, session, tasks, List(tasks.size) { null }) { task, _ -> execute(task) }
    }

    suspend fun runResumable(callId: String, session: String, tasks: List<SubagentTaskRequest>,
        resumeSessions: List<String?>,
        execute: suspend TaskProgress.(SubagentTaskRequest, String?) -> SubagentRunResult): List<SubagentRunResult> {
        val ancestry = currentCoroutineContext()[ToolCallAncestry]
        synchronized(parents) {
            // A child must not queue behind the parent that is waiting for its result.
            check(ancestry?.anyCall { it in parents } != true && parents.add(callId)) { "Nested delegation is unavailable" }
        }
        try {
            val policy = settings.value
            check(policy.enabled) { "Built-in subagents disabled" }
            require(tasks.size in 1..64) { "Submit between 1 and 64 tasks" }
            require(resumeSessions.size == tasks.size)
            resumeSessions.forEach { id -> if (id != null) require(id.matches(Regex("[A-Za-z0-9._-]{1,96}"))) }
            val models = catalog(session)
            val prepared = tasks.map { policy.applyTo(it, models) }
            val trackers = monitor.start(session, callId, prepared)
            return coroutineScope {
                prepared.mapIndexed { index, task ->
                    async {
                        val tracker = trackers[index]
                        tracker.finish(withSlot {
                            tracker.running()
                            tracker.execute(task, resumeSessions[index])
                        })
                    }
                }.awaitAll()
            }
        } finally {
            monitor.finish(session, callId)
            synchronized(parents) { parents.remove(callId) }
        }
    }
}

/** Resolve the complete provider/model pair before starting any task in a batch. */
internal fun SubagentPreferences.applyTo(task: SubagentTaskRequest, catalog: ProviderCatalog): SubagentTaskRequest {
    val primary = catalog.bindings.activeChatModelRef
    val target = when {
        task.templateId != null -> return task
        model != null -> model
        task.providerId == null && task.modelId == null -> primary
        else -> ModelRef(requireNotNull(task.providerId ?: primary?.providerId), requireNotNull(task.modelId ?: primary?.modelId))
    }
    check(target != null && catalog.availableChatModel(target) != null) { "Selected subagent model unavailable" }
    val levels = catalog.reasoningChoices(target)
    val effort = (reasoning ?: task.reasoningLevel)?.takeIf { it in levels }
    val cap = minOf(steps, task.maxSteps ?: steps)
    return object : SubagentTaskRequest by task {
        override val providerId = target.providerId
        override val modelId = target.modelId
        override val reasoningLevel = effort
        override val maxSteps = cap
    }
}
