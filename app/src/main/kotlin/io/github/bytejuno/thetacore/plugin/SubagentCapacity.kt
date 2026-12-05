package io.github.bytejuno.thetacore.plugin

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Host-owned lease capability; it never comes from a plugin key or SDK marker. */
internal class SubagentCapacity(val lease: PluginExecutionBudget.Lease?) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SubagentCapacity>
}

internal suspend fun <T> withSubagentCapacity(action: suspend () -> T): T {
    val lease = currentCoroutineContext()[SubagentCapacity]?.lease ?: return action()
    // Host orchestration must leave the plugin dispatcher. Its return (including cancellation)
    // then reacquires the parent's permit before plugin code resumes. Sibling calls can overlap.
    return lease.withChildren { withContext(Dispatchers.Default + SubagentCapacity(null)) { action() } }
}
