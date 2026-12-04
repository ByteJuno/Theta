package io.github.bytejuno.thetacore.plugin

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** Host-owned lease capability; it never comes from a plugin key or SDK marker. */
internal class SubagentCapacity(val lease: PluginExecutionBudget.Lease?) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SubagentCapacity>
}

internal suspend fun <T> withSubagentCapacity(action: suspend () -> T): T {
    val lease = currentCoroutineContext()[SubagentCapacity]?.lease ?: return action()
    // Child runs must not borrow or release the suspended parent's permit a second time.
    return lease.withChildren { withContext(SubagentCapacity(null)) { action() } }
}
