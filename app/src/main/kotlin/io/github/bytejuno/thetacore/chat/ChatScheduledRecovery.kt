package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

internal data class ScheduledToolRecovery(val record: InvocationRecord, val request: RecoveryRequest)

/** Recovery is projected from durable calls, including those outside the current message page. */
internal fun scheduledToolRecoveries(ledger: InvocationLedger, sessionId: String): List<ScheduledToolRecovery> =
    ledger.pendingRecoveries().mapNotNull { request ->
        ledger.get(request.callId)?.takeIf { it.input.sessionId == sessionId && it.input.unattended }
            ?.let { ScheduledToolRecovery(it, request) }
    }

internal fun requireToolRecovery(record: InvocationRecord, sessionId: String, active: Boolean) {
    require(record.input.sessionId == sessionId)
    if (record.input.unattended) {
        check(!active && record.state.terminal && record.instance?.state != InstanceState.UNCONFIRMED)
    }
    // The host's ledger also compares the recovery ID against the current durable revision.
}

@Composable
internal fun ScheduledRecoveryCards(state: ChatState, resolve: (String, String, RecoveryResolution) -> Unit) {
    if (state.active) return
    val strings = uiStrings()
    state.scheduledRecoveries.forEach { item -> key(item.request.id) {
        val record = item.record
        var confirmation by remember(item.request.id) { mutableStateOf<RecoveryResolution?>(null) }
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.get(R.string.automation_review_effects), style = MaterialTheme.typography.titleMedium)
                Text(record.input.definition?.modelName ?: record.input.modelName.orEmpty())
                Text(strings.get(R.string.automation_review_effects_help))
                Text(strings.get(R.string.chat_recovery_warning))
                if (record.isolation?.resolution == RecoveryResolution.ACCEPTED_UNCERTAINTY)
                    Text(strings.get(R.string.automation_uncertainty_recorded))
                SelectionContainer { Text(record.input.argsJson) }
                record.result?.let { SelectionContainer { Text(it.text) } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThetaSecondaryButton(onClick = { confirmation = RecoveryResolution.VERIFIED_CLEAR }) {
                        Text(strings.get(R.string.chat_verified_clear))
                    }
                    ThetaTextButton(enabled = record.isolation?.resolution != RecoveryResolution.ACCEPTED_UNCERTAINTY,
                        onClick = { confirmation = RecoveryResolution.ACCEPTED_UNCERTAINTY }) {
                        Text(strings.get(R.string.chat_accept_unknown))
                    }
                }
            }
        }
        confirmation?.let { resolution -> ThetaDialog(
            title = strings.get(R.string.automation_review_effects),
            onDismissRequest = { confirmation = null },
            confirmLabel = strings.get(R.string.checkpoint_confirm),
            onConfirm = {
                confirmation = null
                resolve(record.callId, item.request.id, resolution)
            },
            dismissLabel = strings.get(R.string.cancel),
            onDismiss = { confirmation = null },
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.get(if (resolution == RecoveryResolution.VERIFIED_CLEAR)
                    R.string.automation_confirm_clear else R.string.automation_confirm_uncertain))
                Text(strings.get(R.string.automation_review_effects_help))
            }
        } }
    } }
}
