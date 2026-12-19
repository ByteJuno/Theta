package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.automation.ScheduledOutcome
import io.github.bytejuno.thetacore.automation.ScheduledStatus
import io.github.bytejuno.thetacore.automation.lastTaskProgress
import io.github.bytejuno.thetacore.automation.lastTaskReport
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService

/** Called under the chat writer gate before releasing the admitted execution. The UI page and
 * future session selections cannot change this run's persisted safety evidence or completion. */
internal fun scheduledOutcome(host: HostToolExecutionService?, history: SqliteRunHistory?,
    identity: RunIdentity, error: Int?, stoppedByUser: Boolean): ScheduledOutcome = try {
    val disk = requireNotNull(history)
    check(disk.sessionId == identity.sessionId)
    val records = requireNotNull(host?.sessionStore).records().filter {
        it.input.sessionId == identity.sessionId && it.input.runId == identity.runId &&
            it.input.taskChainId == identity.taskChainId
    }
    val attention = disk.hasPendingIntent() || records.any {
        it.state == Status.REJECTED || !it.state.terminal || it.pending != null || it.recoveryPending ||
            it.instance?.state == InstanceState.UNCONFIRMED || it.result?.effect == Effect.UNKNOWN ||
            it.evidence.any { evidence -> evidence.outcome?.effect == Effect.UNKNOWN } ||
            it.receipts.any { receipt -> receipt.decision == Decision.DENY }
    }
    val result = disk.chatResult()
    val clean = !attention && error == null && records.isEmpty() &&
        result?.state == RunState.PAUSED && !result.serverExecutionUnknown
    val status = when {
        stoppedByUser && clean -> ScheduledStatus.STOPPED
        attention -> ScheduledStatus.ATTENTION
        error != null -> ScheduledStatus.FAILED
        result?.state == RunState.COMPLETED -> ScheduledStatus.COMPLETE
        result?.state == RunState.FAILED -> ScheduledStatus.FAILED
        else -> ScheduledStatus.ATTENTION
    }
    val summary = disk.page(null, 40).messages.lastOrNull { it.role == Role.ASSISTANT }
        ?.parts?.filterIsInstance<ContentPart.Text>()?.joinToString("") { it.text }.orEmpty().take(2000)
    if (status == ScheduledStatus.COMPLETE) ScheduledOutcome(status, summary, records.lastTaskProgress(), records.lastTaskReport())
    else ScheduledOutcome(status, summary, cleanInterruption = clean)
} catch (_: Exception) {
    // A read/identity failure cannot establish safe completion or keep recurrence enabled.
    ScheduledOutcome(ScheduledStatus.ATTENTION)
}
