package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.agent.ledger.InvocationLedger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive

/** Slot release follows actual worker exit. Every wakeup must still retry normal ledger admission. */
internal suspend fun awaitToolCapacity(
    callId: String,
    ledger: InvocationLedger,
    budget: PluginExecutionBudget,
    owner: CoroutineScope,
): Boolean {
    val definition = ledger.get(callId)?.input?.definition ?: return false
    if (!owner.isActive) return false
    return budget.awaitCapacity(definition.builtinToolKey ?: definition.owner) && owner.isActive
}
