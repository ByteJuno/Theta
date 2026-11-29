package io.github.bytejuno.thetacore.entry

import androidx.compose.runtime.Composable
import io.github.bytejuno.thetacore.agent.ledger.InvocationLedger
import io.github.bytejuno.thetacore.agent.protocol.toolCallPart
import io.github.bytejuno.thetacore.chat.*

/** Standalone captures have no model message. Project their durable recovery records separately;
 * never append a synthetic assistant turn or change execution/exit evidence to make them visible. */
internal fun quickCaptureRecoveryRecords(ledger: InvocationLedger, sessionId: String) =
    ledger.pendingRecoveries().mapNotNull { ledger.get(it.callId) }.filter {
        it.input.sessionId == sessionId && it.input.binding.provider == QuickEntryContract.CAPTURE_PROVIDER &&
            it.input.definition?.toolKey == QuickEntryContract.CAPTURE_TOOL && !it.input.unattended
    }.associateBy { it.callId }

@Composable
internal fun QuickCaptureRecoveryCards(snapshot: ChatUiSnapshot, actions: ChatUiActions) {
    val state = snapshot.chat
    state.records.values.filter { it.input.binding.provider == QuickEntryContract.CAPTURE_PROVIDER && it.callId in state.recoveries }
        .forEach { record ->
            ToolCard(toolCallPart(record.input.binding, requireNotNull(record.input.definition).modelName, record.input.argsJson),
                record, null, null, state.recoveries[record.callId], snapshot.approval.allowRootLongTerm, actions)
        }
}
