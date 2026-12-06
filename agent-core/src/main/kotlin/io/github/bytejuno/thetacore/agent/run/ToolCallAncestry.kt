package io.github.bytejuno.thetacore.agent.run

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Host execution ancestry, independent of plugin-supplied session IDs and resource names.
 * Detached tool workers receive a snapshot; structured child runs inherit it. */
class ToolCallAncestry private constructor(private val calls: Set<String>) : AbstractCoroutineContextElement(Key) {
    constructor() : this(emptySet())
    fun withCall(callId: String): ToolCallAncestry = ToolCallAncestry(calls + callId)
    fun contains(callId: String): Boolean = callId in calls
    fun anyCall(predicate: (String) -> Boolean): Boolean = calls.any(predicate)
    companion object Key : CoroutineContext.Key<ToolCallAncestry>
}
